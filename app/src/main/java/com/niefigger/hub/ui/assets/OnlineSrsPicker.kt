package com.niefigger.hub.ui.assets

import com.niefigger.hub.R
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.database.BackupAssets
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.fmt.SrsSourcePolicy
import com.niefigger.hub.ui.ThemedActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One searchable online catalog for both the route editor and Assets. */
internal object OnlineSrsPicker {
    data class Item(val name: String, val downloadUrl: String, val provider: String)

    private fun githubTree(owner: String, repo: String, branch: String, folder: String, label: String): List<Item> {
        val endpoint = "https://api.github.com/repos/$owner/$repo/git/trees/$branch?recursive=1"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "NieFiggerHub-SRS-Catalog")
        }
        try {
            check(connection.responseCode == 200) { "GitHub catalog HTTP ${connection.responseCode}: $label" }
            val body = connection.inputStream.bufferedReader().use { reader ->
                val result = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val n = reader.read(buffer)
                    if (n < 0) break
                    check(result.length + n <= 8 * 1024 * 1024) { "GitHub catalog too large: $label" }
                    result.append(buffer, 0, n)
                }
                result.toString()
            }
            val json = JSONObject(body)
            check(!json.optBoolean("truncated")) { "$label catalog is truncated" }
            val tree = json.getJSONArray("tree")
            val results = mutableListOf<Item>()
            for (i in 0 until tree.length()) {
                val item = tree.getJSONObject(i)
                val path = item.optString("path")
                if (item.optString("type") != "blob") continue
                val filename = path.substringAfterLast('/')
                if (!filename.endsWith(".srs") || !BackupAssets.validName(filename) ||
                    SrsSourcePolicy.protectedLocal(filename)) continue
                if (!filename.startsWith("geoip-") && !filename.startsWith("geosite-")) continue
                if (folder.isNotBlank() && path != "$folder/rule-set-${filename.substringBefore('-')}/$filename") continue
                if (folder.isBlank() && path != filename) continue
                val encodedPath = path.split('/').joinToString("/") { android.net.Uri.encode(it) }
                results.add(Item(filename, "https://raw.githubusercontent.com/$owner/$repo/$branch/$encodedPath", label))
            }
            return results
        } finally { connection.disconnect() }
    }

    private fun onlineCatalog(provider: Int): List<Item> = when (provider) {
        0 -> githubTree("SagerNet", "sing-geosite", "rule-set", "", "SagerNet") +
             githubTree("SagerNet", "sing-geoip", "rule-set", "", "SagerNet")
        1 -> githubTree("runetfreedom", "russia-v2ray-rules-dat", "release", "sing-box", "RunetFreedom")
        else -> emptyList()
    }.distinctBy { it.name }.sortedBy { it.name }

    fun show(activity: ThemedActivity, installed: Set<String> = emptySet(), onSelect: (Item) -> Unit) {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        val provider = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, arrayOf("SagerNet", "RunetFreedom"))
            setSelection(if (DataStore.rulesProvider == 5) 1 else 0)
        }
        val search = EditText(activity).apply { hint = activity.getString(R.string.srs_search_online); setSingleLine(true) }
        val list = ListView(activity)
        container.addView(provider)
        container.addView(search)
        container.addView(list, LinearLayout.LayoutParams(-1, (300 * activity.resources.displayMetrics.density).toInt()))
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(activity.getString(R.string.srs_online_catalog))
            .setView(container).setNegativeButton(android.R.string.cancel, null).create()
        var catalog: List<Item>? = null
        var requestId = 0
        var requestedProvider = -1
        var loadedProvider = -1
        var request: Job? = null
        fun status(message: String) {
            list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, listOf(message))
            list.onItemClickListener = null
        }
        fun refresh() {
            val loaded = catalog ?: return
            if (loadedProvider != provider.selectedItemPosition) return
            val query = search.text.toString().trim()
            val visible = loaded.filter { it.name.contains(query, ignoreCase = true) }
            if (visible.isEmpty()) { status(activity.getString(R.string.srs_no_matches)); return }
            list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1,
                visible.map {
                    val name = it.name.removeSuffix(".srs")
                    if (it.name in installed) activity.getString(R.string.srs_installed_label, name) else name
                })
            list.setOnItemClickListener { _, _, position, _ ->
                if (loadedProvider != provider.selectedItemPosition) return@setOnItemClickListener
                val item = visible.getOrNull(position) ?: return@setOnItemClickListener
                dialog.dismiss()
                onSelect(item)
            }
        }
        fun load() {
            val selected = provider.selectedItemPosition
            if (selected == requestedProvider) return
            requestedProvider = selected
            val id = ++requestId
            request?.cancel()
            catalog = null
            loadedProvider = -1
            status(activity.getString(R.string.srs_catalog_loading))
            request = activity.lifecycleScope.launch {
                try {
                    val loaded = runInterruptible(Dispatchers.IO) { onlineCatalog(selected) }
                    if (id != requestId || !dialog.isShowing) return@launch
                    catalog = loaded
                    loadedProvider = selected
                    refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (id != requestId || !dialog.isShowing) return@launch
                    requestedProvider = -1
                    status(activity.getString(R.string.srs_catalog_failed, e.message ?: e.javaClass.simpleName))
                    list.setOnItemClickListener { _, _, _, _ -> load() }
                }
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refresh() }
            override fun afterTextChanged(s: Editable?) {}
        })
        dialog.setOnDismissListener { requestId++; request?.cancel() }
        dialog.show()
        provider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { load() }
        }
        load()
    }
}

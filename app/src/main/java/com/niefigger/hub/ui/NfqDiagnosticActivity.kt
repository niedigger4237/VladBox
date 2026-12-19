package com.niefigger.hub.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.niefigger.hub.R
import com.niefigger.hub.diagnostics.nfq.NfqDiagnostic
import com.niefigger.hub.ui.compose.HubTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class NfqDiagnosticActivity : ThemedActivity() {
    private val active = AtomicBoolean(false)
    private var running by mutableStateOf(false)
    private var probing by mutableStateOf(false)
    private var digest by mutableStateOf("")
    private var trusted by mutableStateOf(false)
    private var output by mutableStateOf("")
    private var result by mutableStateOf<Int?>(null)
    private var network by mutableStateOf(R.string.nfq_network_unknown)
    private var previous: Network? = null
    private var callbackRegistered = false
    private val cm by lazy { getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { runOnUiThread { refreshNetwork() } }
        override fun onLost(network: Network) { runOnUiThread { refreshNetwork() } }
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            runOnUiThread { refreshNetwork() }
        }
    }
    private fun append(message: String) {
        runOnUiThread {
            if (!isDestroyed) output = (output + "\n" + message).takeLast(32_768)
        }
    }

    private fun refreshNetwork(initial: Boolean = false) {
        if (!active.get()) return
        val next = cm.activeNetwork
        val caps = next?.let { cm.getNetworkCapabilities(it) }
        val nextLabel = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> R.string.nfq_network_vpn
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> R.string.nfq_network_wifi
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> R.string.nfq_network_cell
            else -> R.string.nfq_network_unknown
        }
        if (!initial && (next != previous || nextLabel != network) && running) {
            NfqDiagnostic.stop()
            append(getString(R.string.nfq_network_changed))
        }
        previous = next
        network = nextLabel
    }

    override fun onStart() {
        super.onStart()
        active.set(true)
        refreshNetwork(true)
        // The app supports older Android releases; no callback on unsupported SDKs.
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            callbackRegistered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        }
    }

    override fun onStop() {
        active.set(false)
        if (running) NfqDiagnostic.stop()
        if (callbackRegistered) {
            runCatching { cm.unregisterNetworkCallback(callback) }
            callbackRegistered = false
        }
        super.onStop()
    }

    private fun probe() {
        if (running || probing) return
        probing = true
        trusted = false
        digest = ""
        result = null
        output = ""
        lifecycleScope.launch {
            try {
                val report = withContext(Dispatchers.IO) { NfqDiagnostic.probe(applicationContext) }
                append(report.out)
                if (report.err.isNotBlank()) append(report.err)
                if (report.ok) digest = report.out.lineSequence().map { it.trim() }
                    .firstOrNull { it.matches(Regex("SHA256=[0-9a-f]{64}")) }?.substringAfter("=") ?: ""
                result = if (report.ok && digest.isNotBlank()) R.string.nfq_probe_pass else R.string.nfq_failed
            } catch (_: Exception) { result = R.string.nfq_failed }
            finally { probing = false }
        }
    }

    private fun start(local: Boolean) {
        if (!active.get() || running || probing || !trusted || digest.isBlank()) return
        running = true
        result = null
        val hash = digest
        lifecycleScope.launch {
            try {
                val ok = withContext(Dispatchers.IO) {
                    NfqDiagnostic.run(applicationContext, hash, local, active::get, ::append)
                }
                result = if (ok) R.string.nfq_pass else R.string.nfq_failed
            } finally { running = false }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ComposeView(this).apply {
            setContent {
                HubTheme {
                    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.nfq_title)) },
                        navigationIcon = { TextButton(onClick = { finish() }) { Text(stringResource(R.string.nfq_back)) } }) }) { padding ->
                        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.nfq_intro))
                            Text(stringResource(network))
                            Text(stringResource(R.string.nfq_binary))
                            Button(onClick = ::probe, enabled = !running && !probing, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.nfq_probe))
                            }
                            if (digest.isNotBlank()) {
                                SelectionContainer { Text("SHA-256: $digest") }
                                Row {
                                    Checkbox(checked = trusted, onCheckedChange = { trusted = it }, enabled = !running)
                                    Text(stringResource(R.string.nfq_trust))
                                }
                            }
                            Button(onClick = { start(false) }, enabled = trusted && !running && !probing,
                                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nfq_start)) }
                            Button(onClick = { start(true) }, enabled = trusted && !running && !probing,
                                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nfq_local)) }
                            OutlinedButton(onClick = { NfqDiagnostic.stop() }, enabled = running,
                                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nfq_stop)) }
                            if (running || probing) LinearProgressIndicator(Modifier.fillMaxWidth())
                            result?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium) }
                            SelectionContainer { Text(output, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        })
    }
}

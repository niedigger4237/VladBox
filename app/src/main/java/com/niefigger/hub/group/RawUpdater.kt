package com.niefigger.hub.group

import com.niefigger.hub.bg.ProcessRuntimeState
import android.annotation.SuppressLint
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.ProfileJsonNames
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.fmt.v2ray.parseV2Ray
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.ktx.*
import libcore.Libcore
import com.niefigger.hub.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.yaml.snakeyaml.error.YAMLException
import androidx.core.net.toUri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Suppress("EXPERIMENTAL_API_USAGE")
object RawUpdater : GroupUpdater() {

    @SuppressLint("Recycle")
    override suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    ) {

        val previousGroupName = proxyGroup.name
        val link = subscription.link
        var proxies: List<AbstractBean>
        if (link.startsWith("content://")) {
            val contentText = app.contentResolver.openInputStream(link.toUri())
                ?.bufferedReader()?.use { it.readText() }

            proxies = contentText?.let { parseRaw(contentText) }
                ?: error(app.getString(R.string.no_proxies_found_in_subscription))
        } else {

            val response = Libcore.newHttpClient().apply {
                trySocks5(DataStore.mixedPort)
                tryH3Direct()
                when (DataStore.appTLSVersion) {
                    "1.3" -> restrictedTLS()
                }
            }.newRequest().apply {
                if (DataStore.allowInsecureOnRequest) {
                    allowInsecure()
                }
                setURL(subscription.link)
                setUserAgent(subscription.customUserAgent.takeIf { it.isNotBlank() } ?: USER_AGENT)
            }.execute()
            proxies = parseRaw(Util.getStringBox(response.contentString))
                ?: error(app.getString(R.string.no_proxies_found))

            subscription.subscriptionUserinfo =
                Util.getStringBox(response.getHeader("Subscription-Userinfo"))

            // 修改默认名字
            if (proxyGroup.name?.startsWith("Subscription #") == true) {
                var remoteName = Util.getStringBox(response.getHeader("content-disposition"))
                if (remoteName.isNotBlank()) {
                    remoteName = Util.decodeFilename(remoteName)
                    if (remoteName.isNotBlank()) {
                        proxyGroup.name = remoteName
                    }
                }
            }
        }

        require(proxies.isNotEmpty()) { "Subscription contains no valid profiles" }
        proxies.forEach { it.initializeDefaultValues() }
        if (subscription.forceResolve) forceResolve(proxies, proxyGroup.id)
        val prepared = SubscriptionRefreshPolicy.prepare(proxies, subscription.deduplication)
        val duplicate = prepared.duplicates

        val added = mutableListOf<String>()
        val updated = linkedMapOf<String, String>()
        val deleted = mutableListOf<String>()
        val changedIds = mutableListOf<Long>()
        val deletedIds = mutableSetOf<Long>()
        var changed = 0
        var reordered = false
        // Route profiles and subscription removals share a process-wide file
        // fence before the Room transaction; inactive snapshots are fresh.
        val refreshContext = currentCoroutineContext()
        refreshContext.ensureActive()
        RouteProfiles.withDependencyFence {
        refreshContext.ensureActive()
        // Individual DAO leases end before Room commits. Keep a single
        // outer boot lease over the entire transaction and selection cleanup.
        com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
        HubDatabase.instance.runInTransaction {
            refreshContext.ensureActive()
            // Re-read after network I/O. Do not resurrect a deleted group or
            // overwrite settings edited while the refresh was in progress.
            val current = HubDatabase.groupDao.getById(proxyGroup.id)
                ?: error("Subscription group no longer exists")
            require(current.type == com.niefigger.hub.GroupType.SUBSCRIPTION) {
                "Group is no longer a subscription"
            }
            val settings = current.subscription ?: error("Group is no longer a subscription")
            require(settings.link == link && settings.forceResolve == subscription.forceResolve &&
                settings.deduplication == subscription.deduplication &&
                settings.customUserAgent == subscription.customUserAgent &&
                settings.updateWhenConnectedOnly == subscription.updateWhenConnectedOnly &&
                (byUser || (settings.autoUpdate == true &&
                    (!settings.updateWhenConnectedOnly || ProcessRuntimeState.serviceState.connected)))) {
                "Subscription settings changed during update; refresh again"
            }
            val exists = HubDatabase.proxyDao.getByGroup(proxyGroup.id)
            val localChains = exists.filter { it.chainBean != null }
            val plan = SubscriptionRefreshPolicy.match(exists.filter { it.chainBean == null }, prepared.beans)
            if (plan.removed.isNotEmpty()) {
                val routes = RouteProfiles.backupSnapshot()
                val routeRules = routes.profiles.flatMap { snapshot ->
                    snapshot.rules.map { snapshot.name to it }
                }
                val conflicts = SubscriptionDependencyPolicy.conflicts(
                    plan.removed, HubDatabase.proxyDao.getAll(), HubDatabase.groupDao.allGroups(),
                    routeRules)
                require(conflicts.isEmpty()) {
                    "Subscription update would remove referenced profiles. Change these dependencies first: " +
                        conflicts.take(8).joinToString("; ") +
                        if (conflicts.size > 8) " (+${conflicts.size - 8} more)" else ""
                }
            }
            val toUpdate = ArrayList<ProxyEntity>()
            for ((index, entry) in plan.entries.withIndex()) {
                val order = index + 1L
                val bean = entry.bean
                val entity = entry.previous
                if (entity == null) {
                    val newId = HubDatabase.proxyDao.addProxy(
                        ProxyEntity(groupId = proxyGroup.id, userOrder = order).putBean(bean))
                    changed++
                    changedIds.add(newId)
                    added.add(bean.displayName())
                } else {
                    val oldName = entity.displayName()
                    val modified = SubscriptionRefreshPolicy.applyMatchedUpdate(entity, bean)
                    if (modified) {
                        changed++
                        changedIds.add(entity.id)
                        updated[oldName] = bean.displayName()
                    }
                    if (modified || entity.userOrder != order) {
                        if (entity.userOrder != order) reordered = true
                        entity.userOrder = order
                        toUpdate.add(entity)
                    }
                }
            }
            // Local chain definitions are not subscription entries.
            for ((index, entity) in localChains.withIndex()) {
                val order = plan.entries.size + index + 1L
                if (entity.userOrder != order) {
                    reordered = true
                    entity.userOrder = order
                    toUpdate.add(entity)
                }
            }
            if (toUpdate.isNotEmpty()) HubDatabase.proxyDao.updateProxy(toUpdate)
            if (plan.removed.isNotEmpty()) HubDatabase.proxyDao.deleteProxy(plan.removed)
            for (entity in plan.removed) {
                deleted.add(entity.displayName())
                deletedIds.add(entity.id)
                changedIds.add(entity.id)
                changed++
            }
            check(HubDatabase.proxyDao.countByGroup(proxyGroup.id) ==
                (plan.entries.size + localChains.size).toLong()) { "Subscription profile count mismatch" }

            // Keep user edits to group name and settings made during download.
            if (current.name == previousGroupName) current.name = proxyGroup.name
            settings.subscriptionUserinfo = subscription.subscriptionUserinfo
            settings.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
            HubDatabase.groupDao.updateGroup(current)
            proxyGroup.name = current.name
            proxyGroup.subscription = settings
        }
        if (DataStore.selectedProxy in deletedIds) DataStore.selectedProxy = 0L
        }
        }
        // Only send the event after Room commits and the boot fence is
        // released, so a required restart can capture the new revision.
        if (changed > 0 || reordered || previousGroupName != proxyGroup.name)
            // A remote group rename may affect the service notification title.
            // Keep the conservative group-change path for that rare case.
            NieFiggerHub.notifySelectorChanged(listOf(proxyGroup.id), changedIds,
                subscriptionRefresh = previousGroupName == proxyGroup.name)
        // Reporting is not part of the committed transaction. A dismissed
        // activity must not turn a successful refresh into a second failure.
        try {
            userInterface?.onUpdateSuccess(
                proxyGroup, changed, added, updated, deleted, duplicate, byUser
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun parseRaw(text: String, fileName: String = "", onXrayChains: ((List<XrayJsonImport.ImportedChain>) -> Unit)? = null, onXrayProfiles: (() -> Unit)? = null): List<AbstractBean>? {

        val proxies = mutableListOf<AbstractBean>()

        val normalized = text.trim().removePrefix("\uFEFF").trim()
        if (normalized.startsWith(com.niefigger.hub.fmt.PortableChainBundle.PREFIX)) {
            require(onXrayChains != null) { "SN chain bundles require managed profile import" }
            val bundle = com.niefigger.hub.fmt.PortableChainBundle.parse(normalized)
            onXrayChains(bundle.chains)
            return bundle.beans
        }
        require(!normalized.lineSequence().any { it.trim().startsWith(com.niefigger.hub.fmt.PortableChainBundle.PREFIX) }) {
            "Import SN chain bundles separately"
        }
        // Preserve errors for a single SN profile instead of falling back
        // to generic link parsing, which intentionally tolerates bad list entries.
        if (normalized.startsWith("sn://") && !normalized.startsWith("sn://subscription?") &&
            normalized.none { it.isWhitespace() }) {
            return listOf(com.niefigger.hub.fmt.parseUniversal(normalized))
        }
        // A single VLESS URI is unambiguous. Keep its parse error instead of
        // letting lenient JSONTokener interpret a URI prefix as a JSON scalar.
        if (normalized.startsWith("vless://", ignoreCase = true) &&
            !normalized.contains('\n') && !normalized.contains('\r') &&
            !Regex("\\s+[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(normalized)) {
            val bean = parseV2Ray(normalized)
            bean.initializeDefaultValues()
            return listOf(bean)
        }

        // Detect Xray before generic JSON/YAML and preserve its validation errors.
        // JSONTokener also accepts bare words; only structured JSON is a config.
        val jsonReader = if (normalized.startsWith("{") || normalized.startsWith("[")) JSONTokener(normalized) else null
        val jsonCandidate = jsonReader?.let { runCatching { it.nextValue() }.getOrNull() }
        if (XrayJsonImport.recognizes(jsonCandidate)) {
            require(requireNotNull(jsonReader).nextClean() == '\u0000') { "Unexpected content after Xray JSON" }
            return XrayJsonImport.parse(requireNotNull(jsonCandidate), fileName, onXrayChains).also { onXrayProfiles?.invoke() }
        }

        if (text.contains("proxies:")) {

            // clash & meta

            try {

                return SubscriptionClashParser.parse(text, proxies)
            } catch (e: YAMLException) {
                Logs.w(e)
            }
        } else if (text.contains("[Interface]", ignoreCase = true)) {
            // wireguard
            try {
                proxies.addAll(parseWireGuard(text).map {
                    if (it.name.isNullOrBlank()) it.name = ProfileJsonNames.fileName(fileName).orEmpty()
                    it
                })
                return proxies
            } catch (e: Exception) {
                Logs.w(e)
            }
        }

        if (jsonCandidate is JSONObject || jsonCandidate is JSONArray) {
            try {
                parseJSON(jsonCandidate, fileName).takeIf { it.isNotEmpty() }?.let { return it }
            } catch (ignored: Exception) {
            }
        }

        // Plain share links must not depend on Base64 decoding. Only try
        // decoding when the original text did not contain importable links.
        parseProxies(normalized).takeIf { it.isNotEmpty() }?.let { return it }

        val decoded = runCatching { normalized.decodeBase64UrlSafe() }.getOrNull()
        if (!decoded.isNullOrBlank() && decoded != normalized) {
            parseProxies(decoded.trim().removePrefix("\uFEFF").trim())
                .takeIf { it.isNotEmpty() }?.let { return it }
        }

        return null
    }

    fun clashCipher(cipher: String): String = SubscriptionClashParser.clashCipher(cipher)

    fun parseWireGuard(conf: String): List<WireGuardBean> {
        val result = com.niefigger.hub.fmt.wireguard.WireGuardConf.parseWithWarnings(conf)
        result.warnings.forEach { Logs.w(it) }
        return listOf(result.bean)
    }

    fun parseJSON(json: Any, fileName: String = ""): List<AbstractBean> =
        SubscriptionJsonParser.parseJSON(json, fileName)
}

package io.nekohasekai.sagernet.group

import android.annotation.SuppressLint
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.ProfileJsonNames
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria1Json
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.parseTrojanGo
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.XrayJsonImport
import io.nekohasekai.sagernet.fmt.v2ray.isTLS
import io.nekohasekai.sagernet.fmt.v2ray.parseV2Ray
import io.nekohasekai.sagernet.fmt.v2ray.setTLS
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.ktx.*
import libcore.Libcore
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.yaml.snakeyaml.TypeDescription
import org.yaml.snakeyaml.Yaml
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
        io.nekohasekai.sagernet.bg.root.RootBootInputs.fenceTransaction {
        SagerDatabase.instance.runInTransaction {
            refreshContext.ensureActive()
            // Re-read after network I/O. Do not resurrect a deleted group or
            // overwrite settings edited while the refresh was in progress.
            val current = SagerDatabase.groupDao.getById(proxyGroup.id)
                ?: error("Subscription group no longer exists")
            require(current.type == io.nekohasekai.sagernet.GroupType.SUBSCRIPTION) {
                "Group is no longer a subscription"
            }
            val settings = current.subscription ?: error("Group is no longer a subscription")
            require(settings.link == link && settings.forceResolve == subscription.forceResolve &&
                settings.deduplication == subscription.deduplication &&
                settings.customUserAgent == subscription.customUserAgent &&
                settings.updateWhenConnectedOnly == subscription.updateWhenConnectedOnly &&
                (byUser || (settings.autoUpdate == true &&
                    (!settings.updateWhenConnectedOnly || DataStore.serviceState.connected)))) {
                "Subscription settings changed during update; refresh again"
            }
            val exists = SagerDatabase.proxyDao.getByGroup(proxyGroup.id)
            val localChains = exists.filter { it.chainBean != null }
            val plan = SubscriptionRefreshPolicy.match(exists.filter { it.chainBean == null }, prepared.beans)
            if (plan.removed.isNotEmpty()) {
                val routes = RouteProfiles.backupSnapshot()
                val routeRules = routes.profiles.flatMap { snapshot ->
                    snapshot.rules.map { snapshot.name to it }
                }
                val conflicts = SubscriptionDependencyPolicy.conflicts(
                    plan.removed, SagerDatabase.proxyDao.getAll(), SagerDatabase.groupDao.allGroups(),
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
                    val newId = SagerDatabase.proxyDao.addProxy(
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
            if (toUpdate.isNotEmpty()) SagerDatabase.proxyDao.updateProxy(toUpdate)
            if (plan.removed.isNotEmpty()) SagerDatabase.proxyDao.deleteProxy(plan.removed)
            for (entity in plan.removed) {
                deleted.add(entity.displayName())
                deletedIds.add(entity.id)
                changedIds.add(entity.id)
                changed++
            }
            check(SagerDatabase.proxyDao.countByGroup(proxyGroup.id) ==
                (plan.entries.size + localChains.size).toLong()) { "Subscription profile count mismatch" }

            // Keep user edits to group name and settings made during download.
            if (current.name == previousGroupName) current.name = proxyGroup.name
            settings.subscriptionUserinfo = subscription.subscriptionUserinfo
            settings.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
            SagerDatabase.groupDao.updateGroup(current)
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
            SagerNet.notifySelectorChanged(listOf(proxyGroup.id), changedIds,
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
        if (normalized.startsWith(io.nekohasekai.sagernet.fmt.PortableChainBundle.PREFIX)) {
            require(onXrayChains != null) { "SN chain bundles require managed profile import" }
            val bundle = io.nekohasekai.sagernet.fmt.PortableChainBundle.parse(normalized)
            onXrayChains(bundle.chains)
            return bundle.beans
        }
        require(!normalized.lineSequence().any { it.trim().startsWith(io.nekohasekai.sagernet.fmt.PortableChainBundle.PREFIX) }) {
            "Import SN chain bundles separately"
        }
        // Preserve errors for a single SN profile instead of falling back
        // to generic link parsing, which intentionally tolerates bad list entries.
        if (normalized.startsWith("sn://") && !normalized.startsWith("sn://subscription?") &&
            normalized.none { it.isWhitespace() }) {
            return listOf(io.nekohasekai.sagernet.fmt.parseUniversal(normalized))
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

                val yaml = Yaml().apply {
                    addTypeDescription(TypeDescription(String::class.java, "str"))
                }.loadAs(text, Map::class.java)

                val globalClientFingerprint = yaml["global-client-fingerprint"]?.toString() ?: ""

                for (proxy in (yaml["proxies"] as? (List<Map<String, Any?>>) ?: error(
                    app.getString(R.string.no_proxies_found_in_file)
                ))) {
                    // Note: YAML numbers parsed as "Long"

                    when (proxy["type"] as String) {
                        "socks5" -> {
                            proxies.add(SOCKSBean().apply {
                                serverAddress = proxy["server"] as String
                                serverPort = proxy["port"].toString().toInt()
                                username = proxy["username"]?.toString()
                                password = proxy["password"]?.toString()
                                name = proxy["name"]?.toString()
                            })
                        }

                        "http" -> {
                            proxies.add(HttpBean().apply {
                                serverAddress = proxy["server"] as String
                                serverPort = proxy["port"].toString().toInt()
                                username = proxy["username"]?.toString()
                                password = proxy["password"]?.toString()
                                setTLS(proxy["tls"]?.toString() == "true")
                                sni = proxy["sni"]?.toString()
                                name = proxy["name"]?.toString()
                                allowInsecure = proxy["skip-cert-verify"]?.toString() == "true"
                            })
                        }

                        "ss" -> {
                            val ssPlugin = mutableListOf<String>()
                            if (proxy.contains("plugin")) {
                                val opts = proxy["plugin-opts"] as Map<String, Any?>
                                when (proxy["plugin"]) {
                                    "obfs" -> {
                                        ssPlugin.apply {
                                            add("obfs-local")
                                            add("obfs=" + (opts["mode"]?.toString() ?: ""))
                                            add("obfs-host=" + (opts["host"]?.toString() ?: ""))
                                        }
                                    }

                                    "v2ray-plugin" -> {
                                        ssPlugin.apply {
                                            add("v2ray-plugin")
                                            add("mode=" + (opts["mode"]?.toString() ?: ""))
                                            if (opts["mode"]?.toString() == "true") add("tls")
                                            add("host=" + (opts["host"]?.toString() ?: ""))
                                            add("path=" + (opts["path"]?.toString() ?: ""))
                                            if (opts["mux"]?.toString() == "true") add("mux=8")
                                        }
                                    }
                                }
                            }
                            proxies.add(ShadowsocksBean().apply {
                                serverAddress = proxy["server"] as String
                                serverPort = proxy["port"].toString().toInt()
                                password = proxy["password"]?.toString()
                                method = clashCipher(proxy["cipher"] as String)
                                plugin = ssPlugin.joinToString(";")
                                name = proxy["name"]?.toString()
                            })
                        }

                        "vmess", "vless", "trojan" -> {
                            val bean = when (proxy["type"] as String) {
                                "vmess" -> VMessBean()
                                "vless" -> VMessBean().apply {
                                    alterId = -1 // make it VLESS
                                    packetEncoding = 2 // clash meta default XUDP
                                }

                                "trojan" -> TrojanBean().apply {
                                    security = "tls"
                                }

                                else -> error("impossible")
                            }

                            bean.serverAddress = proxy["server"]?.toString() ?: continue
                            bean.serverPort = proxy["port"]?.toString()?.toIntOrNull() ?: continue

                            for (opt in proxy) {
                                when (opt.key) {
                                    "name" -> bean.name = opt.value?.toString()
                                    "password" -> if (bean is TrojanBean) bean.password =
                                        opt.value?.toString()

                                    "uuid" -> if (bean is VMessBean) bean.uuid =
                                        opt.value?.toString()

                                    "alterId" -> if (bean is VMessBean && !bean.isVLESS) bean.alterId =
                                        opt.value?.toString()?.toIntOrNull()

                                    "cipher" -> if (bean is VMessBean && !bean.isVLESS) bean.encryption =
                                        (opt.value as? String)

                                    "flow" -> if (bean is VMessBean && bean.isVLESS) {
                                        (opt.value as? String)?.let {
                                            if (it.contains("xtls-rprx-vision")) {
                                                bean.encryption = "xtls-rprx-vision"
                                            }
                                        }
                                    }

                                    "packet-encoding" -> if (bean is VMessBean) {
                                        bean.packetEncoding = when ((opt.value as? String)) {
                                            "packetaddr" -> 1
                                            "xudp" -> 2
                                            else -> 0
                                        }
                                    }

                                    "tls" -> if (bean is VMessBean) {
                                        bean.security =
                                            if (opt.value as? Boolean == true) "tls" else ""
                                    }

                                    "servername", "sni" -> bean.sni = opt.value?.toString()

                                    "alpn" -> bean.alpn =
                                        (opt.value as? List<Any>)?.joinToString("\n")

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        opt.value as? Boolean == true

                                    "client-fingerprint" -> bean.utlsFingerprint =
                                        opt.value as String

                                    "reality-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (realityOpt in it) {
                                            bean.security = "tls"

                                            when (realityOpt.key) {
                                                "public-key" -> bean.realityPubKey =
                                                    realityOpt.value?.toString()

                                                "short-id" -> bean.realityShortId =
                                                    realityOpt.value?.toString()

                                                "mldsa65-verify", "mldsa65Verify", "mldsa65_verify", "pqv" -> bean.realityMldsa65Verify =
                                                    io.nekohasekai.sagernet.fmt.v2ray.validateRealityMldsa65(realityOpt.value?.toString().orEmpty())
                                            }
                                        }
                                    }

                                    "network" -> {
                                        when (opt.value) {
                                            "h2", "http" -> bean.type = "http"
                                            "ws", "grpc" -> bean.type = opt.value as String
                                        }
                                    }

                                    "ws-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (wsOpt in it) {
                                            when (wsOpt.key) {
                                                "headers" -> (wsOpt.value as? Map<Any, Any?>)?.forEach { (key, value) ->
                                                    when (key.toString().lowercase()) {
                                                        "host" -> {
                                                            bean.host = value?.toString()
                                                        }
                                                    }
                                                }

                                                "path" -> {
                                                    bean.path = wsOpt.value?.toString()
                                                }

                                                "max-early-data" -> {
                                                    bean.wsMaxEarlyData =
                                                        wsOpt.value?.toString()?.toIntOrNull()
                                                }

                                                "early-data-header-name" -> {
                                                    bean.earlyDataHeaderName =
                                                        wsOpt.value?.toString()
                                                }

                                                "v2ray-http-upgrade" -> {
                                                    if (wsOpt.value as? Boolean == true) {
                                                        bean.type = "httpupgrade"
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    "h2-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (h2Opt in it) {
                                            when (h2Opt.key) {
                                                "host" -> bean.host =
                                                    (h2Opt.value as? List<Any>)?.joinToString("\n")

                                                "path" -> bean.path = h2Opt.value?.toString()
                                            }
                                        }
                                    }

                                    "http-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (httpOpt in it) {
                                            when (httpOpt.key) {
                                                "path" -> bean.path =
                                                    (httpOpt.value as? List<Any>)?.joinToString("\n")

                                                "headers" -> {
                                                    (httpOpt.value as? Map<Any, List<Any>>)?.forEach { (key, value) ->
                                                        when (key.toString().lowercase()) {
                                                            "host" -> {
                                                                bean.host = value.joinToString("\n")
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    "grpc-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (grpcOpt in it) {
                                            when (grpcOpt.key) {
                                                "grpc-service-name" -> bean.path =
                                                    grpcOpt.value?.toString()
                                            }
                                        }
                                    }

                                    "smux" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (smuxOpt in it) {
                                            when (smuxOpt.key) {
                                                "enabled" -> bean.enableMux =
                                                    smuxOpt.value.toString() == "true"

                                                "max-streams" -> bean.muxConcurrency =
                                                    smuxOpt.value.toString().toInt()

                                                "padding" -> bean.muxPadding =
                                                    smuxOpt.value.toString() == "true"
                                            }
                                        }
                                    }

                                    "ech-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (echOpt in it) {
                                            when (echOpt.key) {
                                                "enable" -> bean.enableECH =
                                                    echOpt.value.toString() == "true"
                                            }
                                        }
                                    }
                                }
                            }
                            proxies.add(bean)
                        }

                        "anytls" -> {
                            val bean = AnyTLSBean()
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value as String
                                    "port" -> bean.serverPort = opt.value.toString().toInt()
                                    "password" -> bean.password = opt.value.toString()
                                    "client-fingerprint" -> bean.utlsFingerprint =
                                        opt.value as String

                                    "sni" -> bean.sni = opt.value.toString()
                                    "skip-cert-verify" -> bean.allowInsecure =
                                        opt.value.toString() == "true"

                                    "alpn" -> {
                                        val alpn = (opt.value as? (List<String>))
                                        bean.alpn = alpn?.joinToString("\n")
                                    }
                                }
                            }
                            proxies.add(bean)
                        }

                        "hysteria" -> {
                            val bean = HysteriaBean()
                            bean.protocolVersion = 1
                            var hopPorts = ""
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value as String
                                    "port" -> bean.serverPorts = opt.value.toString()
                                    "ports" -> hopPorts = opt.value.toString()

                                    "obfs" -> bean.obfuscation = opt.value.toString()

                                    "auth-str" -> {
                                        bean.authPayloadType = HysteriaBean.TYPE_STRING
                                        bean.authPayload = opt.value.toString()
                                    }

                                    "sni" -> bean.sni = opt.value.toString()

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        opt.value.toString() == "true"

                                    "up" -> bean.uploadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull()
                                            ?: 100

                                    "down" -> bean.downloadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull()
                                            ?: 100

                                    "recv-window-conn" -> bean.connectionReceiveWindow =
                                        opt.value.toString().toIntOrNull() ?: 0

                                    "recv-window" -> bean.streamReceiveWindow =
                                        opt.value.toString().toIntOrNull() ?: 0

                                    "disable-mtu-discovery" -> bean.disableMtuDiscovery =
                                        opt.value.toString() == "true" || opt.value.toString() == "1"

                                    "alpn" -> {
                                        val alpn = (opt.value as? (List<String>))
                                        bean.alpn = alpn?.joinToString("\n") ?: "h3"
                                    }
                                }
                            }
                            if (hopPorts.isNotBlank()) {
                                bean.serverPorts = hopPorts
                            }
                            proxies.add(bean)
                        }

                        "hysteria2" -> {
                            val bean = HysteriaBean()
                            bean.protocolVersion = 2
                            var hopPorts = ""
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value as String
                                    "port" -> bean.serverPorts = opt.value.toString()
                                    "ports" -> hopPorts = opt.value.toString()

                                    "obfs-password" -> bean.obfuscation = opt.value.toString()

                                    "password" -> bean.authPayload = opt.value.toString()

                                    "sni" -> bean.sni = opt.value.toString()

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        opt.value.toString() == "true"

                                    "up" -> bean.uploadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull() ?: 0

                                    "down" -> bean.downloadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull() ?: 0
                                }
                            }
                            if (hopPorts.isNotBlank()) {
                                bean.serverPorts = hopPorts
                            }
                            proxies.add(bean)
                        }

                        "tuic" -> {
                            val bean = TuicBean()
                            var ip = ""
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value.toString()
                                    "ip" -> ip = opt.value.toString()
                                    "port" -> bean.serverPort = opt.value.toString().toInt()

                                    "token" -> {
                                        bean.protocolVersion = 4
                                        bean.token = opt.value.toString()
                                    }

                                    "uuid" -> bean.uuid = opt.value.toString()

                                    "password" -> bean.token = opt.value.toString()

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        opt.value.toString() == "true"

                                    "disable-sni" -> bean.disableSNI =
                                        opt.value.toString() == "true"

                                    "reduce-rtt" -> bean.reduceRTT =
                                        opt.value.toString() == "true"

                                    "sni" -> bean.sni = opt.value.toString()

                                    "alpn" -> {
                                        val alpn = (opt.value as? (List<String>))
                                        bean.alpn = alpn?.joinToString("\n")
                                    }

                                    "congestion-controller" -> bean.congestionController =
                                        opt.value.toString()

                                    "udp-relay-mode" -> bean.udpRelayMode = opt.value.toString()

                                }
                            }
                            if (ip.isNotBlank()) {
                                bean.serverAddress = ip
                                if (bean.sni.isNullOrBlank() && !bean.serverAddress.isNullOrBlank() && !bean.serverAddress.isIpAddress()) {
                                    bean.sni = bean.serverAddress
                                }
                            }
                            proxies.add(bean)
                        }
                    }
                }

                // Fix ent
                proxies.forEach {
                    it.initializeDefaultValues()
                    if (it is StandardV2RayBean) {
                        // 1. SNI
                        if (it.isTLS() && it.sni.isNullOrBlank() && !it.host.isNullOrBlank() && !it.host.isIpAddress()) {
                            it.sni = it.host
                        }
                        // 2. globalClientFingerprint
                        if (!it.realityPubKey.isNullOrBlank() && it.utlsFingerprint.isNullOrBlank()) {
                            it.utlsFingerprint = globalClientFingerprint
                            if (it.utlsFingerprint.isNullOrBlank()) it.utlsFingerprint = "chrome"
                        }
                    }
                }
                return proxies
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

    fun clashCipher(cipher: String): String {
        return when (cipher) {
            "dummy" -> "none"
            else -> cipher
        }
    }

    fun parseWireGuard(conf: String): List<WireGuardBean> {
        val result = io.nekohasekai.sagernet.fmt.wireguard.WireGuardConf.parseWithWarnings(conf)
        result.warnings.forEach { Logs.w(it) }
        return listOf(result.bean)
    }

    fun parseJSON(json: Any, fileName: String = ""): List<AbstractBean> {
        if (XrayJsonImport.recognizes(json)) return XrayJsonImport.parse(json, fileName)
        fun named(bean: AbstractBean, source: JSONObject): AbstractBean {
            bean.initializeDefaultValues()
            bean.name = ProfileJsonNames.metadata(source)
                ?: bean.name.takeIf { it.isNotBlank() }
                ?: ProfileJsonNames.fileName(fileName).orEmpty()
            return bean
        }
        fun outbound(node: JSONObject, container: JSONObject? = null, single: Boolean = true): ConfigBean =
            ConfigBean().applyDefaultValues().apply {
                type = 1
                config = ProfileJsonNames.cleanOutbound(node).toStringPretty()
                name = ProfileJsonNames.importedName(node, container, fileName, single)
            }
        if (json is JSONObject) {
            return when {
                json.has("outbounds") || json.has("endpoints") -> {
                    val nodes = ProfileJsonNames.proxies(json)
                    nodes.map { outbound(it, json, nodes.size == 1) }
                }
                ProfileJsonNames.isEndpoint(json) ||
                    (json.has("type") && json.has("server") && json.has("server_port")) ->
                    listOf(outbound(json))
                json.has("server") && !json.has("type") && !json.has("server_port") && (json.has("up") || json.has("up_mbps")) ->
                    listOf(named(json.parseHysteria1Json(), json))
                json.has("method") -> listOf(named(json.parseShadowsocks(), json))
                json.has("remote_addr") -> listOf(named(json.parseTrojanGo(), json))
                json.has("server") && json.has("server_port") -> listOf(outbound(json))
                else -> emptyList()
            }
        }
        if (json is JSONArray) {
            return (0 until json.length()).flatMap { i ->
                when (val item = json.opt(i)) {
                    is JSONObject, is JSONArray -> parseJSON(item, if (json.length() == 1) fileName else "")
                    else -> emptyList()
                }
            }
        }
        return emptyList()
    }
}

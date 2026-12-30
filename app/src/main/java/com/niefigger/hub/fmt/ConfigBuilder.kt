package com.niefigger.hub.fmt

import com.niefigger.hub.config.routing.RouteConditionValidation
import com.niefigger.hub.config.dns.DnsPresets
import com.niefigger.hub.config.dns.BootstrapDnsPolicy
import com.niefigger.hub.config.dns.DnsClientTuningPolicy
import com.niefigger.hub.config.dns.DnsOptimisticPolicy
import com.niefigger.hub.config.dns.DnsRoutingPolicy
import com.niefigger.hub.config.dns.DnsRuleStrategy
import com.niefigger.hub.config.dns.ServerResolverPolicy
import com.niefigger.hub.util.logging.Logs

import android.widget.Toast
import com.niefigger.hub.*
import com.niefigger.hub.bg.VpnService
import com.niefigger.hub.bg.TunAddressPlan
import com.niefigger.hub.Key
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.RouteProfiles
import com.niefigger.hub.database.ProxyEntity.Companion.TYPE_CONFIG
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.fmt.ConfigBuildResult.IndexEntity
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.util.network.mkPort
import com.niefigger.hub.util.android.PackageCache
import com.niefigger.hub.SingBoxOptions.*
import com.niefigger.hub.plugin.Plugins
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.database.AutoSelectTopologyPolicy
import com.niefigger.hub.fmt.config.ProtonWarpProfile

const val TAG_MIXED = "mixed-in"

const val TAG_PROXY = "proxy"
const val TAG_DIRECT = "direct"
const val TAG_BYPASS = "bypass"
const val TAG_BLOCK = "block"

const val LOCALHOST = "127.0.0.1"

class ConfigBuildResult(
    var config: String,
    var externalIndex: List<IndexEntity>,
    var mainEntId: Long,
    var trafficMap: Map<String, List<ProxyEntity>>,
    var profileTagMap: Map<Long, String>,
    val selectorGroupId: Long,
    val tunAddressPlan: TunAddressPlan? = null,
    val selectorProfileTags: Map<Long, String> = emptyMap(),
    val selectorDependencyIds: Set<Long> = emptySet(),
    val selectorDependencyGroups: Set<Long> = emptySet(),
    val chainTrafficMappings: Map<Long, ChainTrafficMapping> = emptyMap(),
    val routingProfileId: String? = null,
    val managedServiceMode: String? = null,
    internal val userSelectionDigests: Map<Long, String> = emptyMap(),
) {
    internal var handshakeDetour = false
    internal val selectionValidation = com.niefigger.hub.database.SelectionValidation()
    data class IndexEntity(var chain: LinkedHashMap<Int, ProxyEntity>)
}

const val TAG_SOCKS_HELPER = "socks-in"

internal fun buildHandshakeConfig(
    bean: ConfigBean, managed: String, inboundPlan: ManagedInboundPolicy.Plan,
    tunPlan: TunAddressPlan?, ipv6Mode: Int, checkSrs: (com.google.gson.JsonObject) -> Unit,
): String = HandshakeIssue.checked(Code.HD_RUNTIME) {
    require(inboundPlan.vpn && !inboundPlan.test && tunPlan != null && ipv6Mode != IPv6Mode.ONLY)
    val runtime = HandshakeRuntime.compose(bean, managed)
    validateManagedConfig(runtime, false, false, inboundPlan, HandshakeRuntime.dnsRules(), tunPlan, ipv6Mode,
        { error("HD3 requires DNS interception") }, checkSrs)
    runtime
}

fun buildConfig(
    proxy: ProxyEntity, forTest: Boolean = false, forExport: Boolean = false, forSelectorCheck: Boolean = false
): ConfigBuildResult {

    require(proxy.type != ProxyEntity.TYPE_NEKO) { ProxyEntity.LEGACY_NEKO_UNSUPPORTED }
    val configBean = if (proxy.type == TYPE_CONFIG) proxy.requireBean() as ConfigBean else null
    val hd = configBean?.takeIf(ProtonWarpProfile::isHandshake)
    if (hd != null && forExport) {
        return ConfigBuildResult(ProtonWarpProfile.export(hd), emptyList(), proxy.id,
            mapOf(TAG_PROXY to listOf(proxy)), mapOf(proxy.id to TAG_PROXY), -1L)
    }
    if (configBean != null) {
        val bean = configBean
        if (bean.type == 0) {
            HandshakeRuntime.rejectRaw(bean.config)
            return ConfigBuildResult(
                if (forExport) ProfileJsonNames.exportRaw(bean.config, proxy.displayName()) else bean.config,
                listOf(),
                proxy.id, //
                mapOf(TAG_PROXY to listOf(proxy)), //
                mapOf(proxy.id to TAG_PROXY), //
                -1L
            )
        }
    }

    val trafficMap = HashMap<String, List<ProxyEntity>>()
    val chainTrafficDrafts = ArrayList<ChainTrafficMappingPolicy.Draft>()
    val collectChainTraffic = !forTest && !forExport && !forSelectorCheck
    // Arbitrary merged JSON can replace generated routes or outbounds. Do not
    // advertise a managed topology in that case until it can be proven.
    val managedChainTraffic = collectChainTraffic && DataStore.globalCustomConfig.isBlank() &&
        proxy.requireBean().customConfigJson.isBlank()
    val tagMap = LinkedHashMap<Long, String>()
    val selectorProfileTags = LinkedHashMap<Long, String>()
    val globalOutbounds = HashMap<Long, String>()
    val selectorNames = ArrayList<String>()
    var hasAutoSelect = false
    val warpRuntimeChains = mutableListOf<ProtonWarpRuntimeFence.Chain>()
    val userSelectionDigests = linkedMapOf<Long, String>()
    val exportNames = linkedMapOf<String, String>()
    val group = HubDatabase.groupDao.getById(proxy.groupId)
    if (hd != null) AutoSelectTopologyPolicy.requireStandalone(group)

    val dependencyIds = linkedSetOf<Long>()
    val dependencyGroups = linkedSetOf<Long>()

    // Keep one service-mode decision for route eligibility, inbounds and DNS.
    val serviceMode = DataStore.serviceMode
    val routingInputs = if (forTest) null else RouteProfiles.activeInputs()
    val extraRules = routingInputs?.rules.orEmpty().filter { it.enabled }.filter { rule ->
        RouteAdvancedConditions.supported(rule.config, rule.network, serviceMode == Key.MODE_VPN,
            serviceMode == Key.MODE_ROOT_TUN, rule.outbound).also { supported ->
            if (!supported) Logs.w("Skipping routing rule ${rule.id}: conditions or ICMP action unsupported in selected mode")
        }
    }
    val extraProxies =
        if (forTest) mapOf() else HubDatabase.proxyDao.getEntities(extraRules.mapNotNull { rule ->
            rule.outbound.takeIf { it > 0 && it != proxy.id }
        }.toHashSet().toList()).associateBy { it.id }
    if (!forTest) {
        val missing = extraRules.filter { it.outbound > 0L && it.outbound != proxy.id && it.outbound !in extraProxies }
        require(missing.isEmpty()) {
            "Missing explicit routing proxy: " + missing.joinToString(", ") { it.displayName() }
        }
    }
    val buildSelector = !forTest && group?.isSelector == true && !forExport
    val userDNSRuleList = mutableListOf<DNSRule_DefaultOptions>()
    var expectedDnsHijackHead = com.google.gson.JsonArray()
    val domainListDNSDirectForce = mutableListOf<String>()
    val bypassDNSBeans = hashSetOf<AbstractBean>()
    val inboundPlan = ManagedInboundPolicy.plan(serviceMode, forTest,
        DataStore.mixedPort, DataStore.socksPort, DataStore.rootTproxyPort)
    val isVPN = inboundPlan.vpn
    val isRootTun = inboundPlan.rootTun
    val bind = if (!forTest && DataStore.allowAccess) "0.0.0.0" else LOCALHOST
    val defaultOutboundDirect = DnsRoutingPolicy.defaultOutboundDirect(routingInputs?.routeFinal ?: "proxy", forTest)
    val dnsRouting = DnsRoutingPolicy.resolve(routingInputs?.dnsMain ?: "direct", forTest, defaultOutboundDirect)
    val dnsServers = DnsRoutingPolicy.servers(dnsRouting, DnsPresets.direct(), DnsPresets::remote)
    val bootstrap = BootstrapDnsPolicy.select(
        DataStore.dnsBootstrapPreset, DataStore.dnsBootstrapAddress, DataStore.dnsBootstrapTlsName
    )
    val enableDnsRouting = DataStore.enableDnsRouting
    // Managed FakeIP rules match tun-in, which exists in ordinary VPN and ROOT TUN.
    // ROOT TUN auto_redirect does not capture the FakeIP range; helper/mixed modes
    // have no tun-in at all. Never emit dormant or incompatible FakeIP rules there.
    val requestedFakeDns = DnsRuleStrategy.fakeDnsRequested(DataStore.enableFakeDns, forTest, isVPN)
    val needSniff = DataStore.trafficSniffing > 0
    val needSniffOverride = DataStore.trafficSniffing == 2
    val externalIndexMap = ArrayList<IndexEntity>()
    val ipv6Mode = if (forTest) IPv6Mode.ENABLE else DataStore.ipv6Mode
    // Managed ordinary VPN only. Raw configs, exports and the separate ROOT engines keep their existing semantics.
    val tunPlan = if (isVPN && !forTest && !forExport && !forSelectorCheck && ipv6Mode != IPv6Mode.ONLY) {
        val includeIpv6 = ipv6Mode != IPv6Mode.DISABLE
        when (DataStore.tunAddressMode) {
            "automatic" -> TunAddressPlan.select(includeIpv6)
            "manual" -> TunAddressPlan.manual(DataStore.tunIpv4Subnet, DataStore.tunIpv6Subnet, includeIpv6)
            else -> error("Unknown TUN address mode")
        }
    } else null

    fun genDomainStrategy(noAsIs: Boolean): String {
        return when {
            !noAsIs -> ""
            ipv6Mode == IPv6Mode.DISABLE -> "ipv4_only"
            ipv6Mode == IPv6Mode.PREFER -> "prefer_ipv6"
            ipv6Mode == IPv6Mode.ONLY -> "ipv6_only"
            else -> "prefer_ipv4"
        }
    }

    return MyOptions().apply {
        // root-режимы: ядро во внешнем процессе, статистика и проверка связи идут через Clash API
        val rootMode = serviceMode in listOf(
            Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY, Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS
        )
        if (!forTest && (!forExport || DataStore.enableClashAPI || rootMode)) experimental = ExperimentalOptions().apply {
            clash_api = ClashAPIOptions().apply {
                external_controller = "127.0.0.1:9090"
                if (!forExport) secret = com.niefigger.hub.bg.proto.ClashApiSecret.value
                if (DataStore.enableClashAPI) external_ui = NieFiggerHub.application.filesDir.resolve("yacd").absolutePath
            }
        }

        log = LogOptions().apply {
            level = when (DataStore.logLevel) {
                0 -> "panic"
                1 -> "warn"
                2 -> "info"
                3 -> "debug"
                4 -> "trace"
                else -> "info"
            }
        }

        dns = DNSOptions().apply {
            servers = mutableListOf()
            rules = mutableListOf()
        }

        val defaultDnsStrategy = DnsRuleStrategy.globalStrategy(DataStore.dnsGlobalStrategy, ipv6Mode)
        // Modern DNS uses a global strategy. IPv4 FakeIP is unavailable
        // for IPv6-only strategy; never emit a legacy per-rule override.
        val useFakeDns = DnsRuleStrategy.fakeDnsEnabled(requestedFakeDns, defaultDnsStrategy)
        if (requestedFakeDns && !useFakeDns) {
            Logs.i("Modern DNS: IPv4 FakeDNS disabled for IPv6-only strategy")
        }

        inbounds = managedInbounds(inboundPlan, bind, {
            val rootDaemon = com.niefigger.hub.bg.root.RootDaemon
            include_interface = listOf("lo") + rootDaemon.configuredTunInterfaces()
            val self = android.os.Process.myUid()
            val selected = if (DataStore.proxyApps) rootDaemon.appUids() else emptyList()
            if (DataStore.proxyApps && !DataStore.bypass) {
                // AsteriskBOX keeps root and netd in the whitelist for shared traffic.
                include_uid = (selected + listOf(0, 1052)).distinct().sorted()
            }
            exclude_uid = (listOf(self) + if (DataStore.proxyApps && DataStore.bypass) selected else emptyList()).distinct().sorted()
            val bypassTags = DataStore.rootTunBypassRuleSets.split(Regex("[,;\\s]+"))
                .filter { it.isNotBlank() }.distinct()
            require(bypassTags.all { it.matches(Regex("geoip:[A-Za-z0-9._!-]+")) }) {
                "ROOT TUN bypass requires GeoIP SRS tags"
            }
            if (bypassTags.isNotEmpty()) route_exclude_address_set = bypassTags
        }) {
            stack = when (DataStore.tunImplementation) {
                TunImplementation.GVISOR -> "gvisor"
                TunImplementation.SYSTEM -> "system"
                else -> "mixed"
            }
            endpoint_independent_nat = true
            mtu = DataStore.mtu
            // sniff / domain_strategy moved to route rule actions (sing-box >= 1.13)
            address = when (ipv6Mode) {
                IPv6Mode.DISABLE -> listOf(tunPlan?.cidr4 ?: (VpnService.PRIVATE_VLAN4_CLIENT + "/28"))
                IPv6Mode.ONLY -> listOf(VpnService.PRIVATE_VLAN6_CLIENT + "/126")
                else -> listOf(
                    tunPlan?.cidr4 ?: (VpnService.PRIVATE_VLAN4_CLIENT + "/28"),
                    tunPlan?.cidr6 ?: (VpnService.PRIVATE_VLAN6_CLIENT + "/126")
                )
            }
        }

        if (hd != null) {
            HandshakeRuntime.admit(
                isVPN && serviceMode == Key.MODE_VPN && tunPlan != null && !forTest && !forSelectorCheck && !buildSelector,
                try { libcore.Libcore.handshakeDetourSupported() } catch (_: LinkageError) { false },
                defaultOutboundDirect || DataStore.allowAccess || DataStore.proxyApps || DataStore.bypassLan ||
                    DataStore.bypassLanInCore || DataStore.appendHttpProxy || DataStore.tetherWifi ||
                    DataStore.tetherUsb || DataStore.tetherBluetooth || DataStore.tetherEthernet ||
                    DataStore.tetherCustom.isNotBlank(),
                DataStore.globalCustomConfig.isNotBlank() || requestedFakeDns,
                routingInputs?.rules.orEmpty().any { it.enabled }, routingInputs?.dnsRulesJson
            )
            val json = buildHandshakeConfig(hd, serializeManagedConfig(this) { "" }, inboundPlan, tunPlan, ipv6Mode) {
                ManagedSrsReferences.check(it, NieFiggerHub.application.externalAssets)
            }
            return ConfigBuildResult(json, emptyList(), proxy.id, mapOf(TAG_PROXY to listOf(proxy)),
                mapOf(proxy.id to TAG_PROXY), -1L, tunPlan, routingProfileId = routingInputs?.id,
                managedServiceMode = serviceMode).also { it.handshakeDetour = true }
        }

        outbounds = mutableListOf()
        endpoints = mutableListOf()

        // init routing object
        route = RouteOptions().apply {
            // every outbound / endpoint resolves its server address with the direct DNS
            default_domain_resolver = "dns-direct"
            auto_detect_interface = true
            rules = mutableListOf()
            rule_set = mutableListOf()
        }

        // returns outbound tag
        fun buildChain(
            chainId: Long, entity: ProxyEntity,
            profileList: List<ProxyEntity> = entity.resolveBuildChain(dependencyIds, dependencyGroups)
        ): String {
            AutoSelectRuntime.checkTopology(entity, profileList)
            if (entity.isAutoGroup()) {
                val tag = SelectorRoutingPolicy.proposedHopTag(chainId, 0, 0, entity.id, buildSelector) {
                    SelectorRoutingPolicy.allocateName(entity.displayName(), selectorNames,
                        setOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK))
                }
                val strategy = SingBoxOptionsUtil.domainStrategy("server")
                val groupOptions = if (entity.type == ProxyEntity.TYPE_USER_AUTO_SELECT) {
                    require(!forExport) { "Local selection export is unavailable" }
                    val resolved = com.niefigger.hub.database.UserAutoSelectStore.runtime(entity)
                    val previous = userSelectionDigests.put(entity.id, resolved.digest)
                    require(previous == null || previous == resolved.digest)
                    dependencyGroups.add(resolved.sourceId)
                    dependencyIds.addAll(resolved.dependencies)
                    AutoSelectRuntime.render(resolved.native, entity.id, tag, selectorNames, forTest, false, strategy)
                } else AutoSelectRuntime.generate(requireNotNull(entity.autoSelectBean),
                    entity.id, tag, selectorNames, forTest, forExport, strategy)
                hasAutoSelect = true
                outbounds.addAll(groupOptions.outbounds)
                bypassDNSBeans.addAll(groupOptions.ingress)
                trafficMap[tag] = listOf(entity)
                if (forExport) exportNames[tag] = entity.displayName()
                return tag
            }
            val warpProfiles = profileList.filter { (it.requireBean() as? ConfigBean)?.let(com.niefigger.hub.fmt.config.ProtonWarpProfile::isProfile) == true }
            if (warpProfiles.isNotEmpty()) {
                require(profileList.size == 1 && warpProfiles.single().id == entity.id) { "Proton over WARP must be used as a standalone managed profile" }
                val bean = warpProfiles.single().requireBean() as ConfigBean
                val exitTag = SelectorRoutingPolicy.proposedHopTag(chainId, 0, 0, entity.id, buildSelector) {
                    SelectorRoutingPolicy.allocateName(entity.displayName(), selectorNames, setOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK))
                }
                val outerTag = "c-$chainId-1-${entity.id}"
                val rendered = com.niefigger.hub.fmt.config.ProtonWarpProfile.render(bean, exitTag, outerTag)
                if (rendered.outerEndpoint) endpoints.add(rendered.outer) else outbounds.add(rendered.outer)
                endpoints.add(rendered.inner)
                warpRuntimeChains += ProtonWarpRuntimeFence.Chain(
                    exitTag, outerTag, rendered.inner.config, rendered.outer.config, rendered.outerEndpoint)
                trafficMap[exitTag] = listOf(entity)
                if (forExport) exportNames[exitTag] = entity.displayName()
                return exitTag
            }
            validateBuildChain(profileList)
            val chainTrafficSet = HashSet<ProxyEntity>().apply {
                plusAssign(profileList)
                add(entity)
            }

            var currentOutbound: SingBoxOption
            lateinit var pastOutbound: SingBoxOption
            lateinit var pastInboundTag: String
            var pastEntity: ProxyEntity? = null
            val externalChainMap = LinkedHashMap<Int, ProxyEntity>()
            externalIndexMap.add(IndexEntity(externalChainMap))
            val chainOutbounds = ArrayList<SingBoxOption>()

            // chainTagOut: v2ray outbound tag for this chain
            var chainTagOut = ""
            val chainTag = "c-$chainId"
            var muxApplied = false
            val dialHops = ArrayList<ChainTrafficMappingPolicy.DialHop>()

            val defaultServerDomainStrategy = SingBoxOptionsUtil.domainStrategy("server")

            profileList.forEachIndexed { index, proxyEntity ->
                val sourceBean = proxyEntity.requireBean()
                // Each external instance owns its mapping address; a repeated profile must
                // never overwrite the runtime endpoint of another instance.
                val runtimeProfile = if (proxyEntity.needExternal())
                    proxyEntity.copy().putBean(sourceBean.clone()) else proxyEntity
                val bean = runtimeProfile.requireBean()

                val needGlobal = SelectorRoutingPolicy.shareIngress(buildSelector, index, profileList.lastIndex)
                if (index == profileList.lastIndex) {
                    bypassDNSBeans += proxyEntity.requireBean()
                }
                val proposedTag = SelectorRoutingPolicy.proposedHopTag(
                    chainId, index, profileList.lastIndex, proxyEntity.id, buildSelector
                ) {
                    SelectorRoutingPolicy.allocateName(entity.displayName(), selectorNames,
                        setOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK))
                }

                // A shared first hop may already have a different tag (for example
                // "proxy" or a selector name). Link to the actual existing tag.
                val reusedTag = if (needGlobal) globalOutbounds[proxyEntity.id] else null
                val tagOut = ServerResolverPolicy.effectiveHopTag(proposedTag, reusedTag)

                if (collectChainTraffic) {
                    // Record the effective tag even when an ingress is reused
                    // and the generation loop will skip creating its outbound.
                    ChainTrafficMappingPolicy.recordHop(
                        dialHops, index, tagOut, { pastInboundTag }
                    ) {
                        ChainTrafficMappingPolicy.DialHop(
                            proxyEntity.id, tagOut, proxyEntity.displayName().take(200),
                            proxyEntity.displayType().take(100), proxyEntity.needExternal())
                    }
                }

                // chain rules
                if (index > 0) {
                    // chain route/proxy rules
                    if (pastEntity!!.needExternal()) {
                        route.rules.add(Rule_DefaultOptions().apply {
                            inbound = listOf(pastInboundTag)
                            outbound = tagOut
                        })
                    } else {
                        pastOutbound._hack_config_map["detour"] = tagOut
                    }
                } else {
                    // index == 0 means last profile in chain / not chain
                    chainTagOut = tagOut
                }

                if (forExport) {
                    exportNames.putIfAbsent(tagOut, if (index == 0) entity.displayName() else proxyEntity.displayName())
                }

                // now tagOut is determined
                if (needGlobal) {
                    if (reusedTag != null) return@forEachIndexed
                    globalOutbounds[proxyEntity.id] = tagOut
                }

                if (proxyEntity.needExternal()) { // externel outbound
                    val localPort = mkPort()
                    externalChainMap[localPort] = runtimeProfile
                    currentOutbound = Outbound_SocksOptions().apply {
                        type = "socks"
                        server = LOCALHOST
                        server_port = localPort
                    }
                } else {
                    // internal outbound

                    currentOutbound = buildManagedProtocolOptions(bean, forExport)

                    // internal mux
                    if (!muxApplied) {
                        val muxObj = proxyEntity.singMux()
                        if (muxObj != null && muxObj.enabled) {
                            muxApplied = true
                            currentOutbound._hack_config_map["multiplex"] = muxObj.asMap()
                        }
                    }
                }

                // internal & external
                currentOutbound.apply {
                    // udp over tcp
                    try {
                        val sUoT = bean.javaClass.getField("sUoT").get(bean)
                        if (sUoT is Boolean && sUoT && bean !is NaiveBean &&
                            (bean !is SOCKSBean || bean.protocol == SOCKSBean.PROTOCOL_SOCKS5)) {
                            _hack_config_map["udp_over_tcp"] = true
                        }
                    } catch (_: Exception) {
                    }

                    BootstrapDnsPolicy.appendPreviousHopDomain(
                        domainListDNSDirectForce, pastEntity?.requireBean(), defaultServerDomainStrategy
                    )
                    // sing-box >= 1.12: domain_strategy -> domain_resolver
                    val serverStrategy = if (forTest) "" else defaultServerDomainStrategy
                    // Keep explicit resolver options supplied by a managed protocol
                    // builder (notably WireGuard's advanced dialer) or custom outbound.
                    // URL tests retain their existing direct resolver policy.
                    val customResolver = if (this is CustomSingBoxOption)
                        getBasicMap()["domain_resolver"] else null
                    val explicitResolver = _hack_config_map["domain_resolver"] ?: customResolver
                    _hack_config_map["domain_resolver"] =
                        ServerResolverPolicy.options(forTest, serverStrategy, explicitResolver)

                    _hack_config_map["tag"] = tagOut

                    _hack_custom_config = bean.customOutboundJson
                }

                // External proxy need a dokodemo-door inbound to forward the traffic
                // For external proxy software, their traffic must goes to v2ray-core to use protected fd.
                bean.finalAddress = bean.serverAddress
                bean.finalPort = bean.serverPort
                if (bean.canMapping() && proxyEntity.needExternal()) {
                    // With ss protect, don't use mapping
                    var needExternal = true
                    if (index == profileList.lastIndex) {
                        val pluginId = when (bean) {
                            is HysteriaBean -> "hysteria-plugin" // Only Hysteria 1 has an external fallback.
                            else -> ""
                        }
                        if (Plugins.isUsingMatsuriExe(pluginId)) {
                            needExternal = false
                        } else if (Plugins.getPluginExternal(pluginId) != null) {
                            throw Exception("You are using an unsupported $pluginId, please download the correct plugin.")
                        }
                    }
                    if (needExternal) {
                        val mappingPort = mkPort()
                        bean.finalAddress = LOCALHOST
                        bean.finalPort = mappingPort

                        inbounds.add(Inbound_DirectOptions().apply {
                            type = "direct"
                            listen = LOCALHOST
                            listen_port = mappingPort
                            tag = "$chainTag-mapping-$index-${proxyEntity.id}"

                            override_address = bean.serverAddress
                            override_port = bean.serverPort

                            pastInboundTag = tag

                            // no chain rule and not outbound, so need to set to direct
                            if (index == profileList.lastIndex) {
                                route.rules.add(Rule_DefaultOptions().apply {
                                    inbound = listOf(tag)
                                    outbound = TAG_DIRECT
                                })
                            }
                        })
                    }
                }

                if ((bean is WireGuardBean && !proxyEntity.needExternal()) ||
                    (bean is ConfigBean && ProfileJsonNames.isEndpoint(bean.config))) {
                    endpoints.add(currentOutbound)
                } else {
                    outbounds.add(currentOutbound)
                }
                chainOutbounds.add(currentOutbound)
                pastOutbound = currentOutbound
                pastEntity = proxyEntity
            }

            trafficMap[chainTagOut] = chainTrafficSet.toList()
            if (collectChainTraffic) {
                val eligible = managedChainTraffic && profileList.all { hop ->
                    val bean = hop.requireBean()
                    bean !is ConfigBean && bean.customOutboundJson.isBlank() && bean.customConfigJson.isBlank()
                }
                chainTrafficDrafts += ChainTrafficMappingPolicy.Draft(entity.id, chainTagOut,
                    dialHops.toList(), entity.requireBean() is ChainBean || profileList.size > 1, eligible)
            }
            return chainTagOut
        }

        // build outbounds
        if (buildSelector) {
            val list = group.id.let { HubDatabase.proxyDao.getByGroup(it) }
            list.forEach {
                val hops = it.resolveBuildChain(dependencyIds, dependencyGroups)
                if (hops.any { hop -> hop.type == ProxyEntity.TYPE_NEKO }) {
                    require(it.id != proxy.id) { ProxyEntity.LEGACY_NEKO_UNSUPPORTED }
                    Logs.w("Skipping unsupported legacy Neko selector profile ${it.id}")
                } else {
                    tagMap[it.id] = buildChain(it.id, it, hops)
                }
            }
            selectorProfileTags.putAll(tagMap)
            require(selectorProfileTags.values.toSet().size == selectorProfileTags.size) {
                "Selector members must have unique outbound tags"
            }
            val selectedTag = requireNotNull(selectorProfileTags[proxy.id]) {
                "Selected profile is missing from its selector group"
            }
            outbounds.add(0, Outbound_SelectorOptions().apply {
                type = "selector"
                tag = TAG_PROXY
                default_ = selectedTag
                outbounds = selectorProfileTags.values.distinct()
            })
        } else {
            buildChain(0, proxy)
        }
        // build outbounds from route item
        extraProxies.forEach { (key, p) ->
            if (!tagMap.containsKey(key)) tagMap[key] = buildChain(key, p)
        }

        // apply user rules
        for (rule in extraRules) {
            val conditions = try {
                RouteConditionValidation.parse(rule.domains, rule.ip, rule.source, rule.port, rule.sourcePort)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Routing rule ${rule.displayName()}: ${e.message}", e)
            }
            if (rule.packages.isNotEmpty()) {
                PackageCache.awaitLoadSync()
            }
            val uidList = rule.packages.map {
                if (!isVPN) {
                    Toast.makeText(
                        NieFiggerHub.application,
                        NieFiggerHub.application.getString(R.string.route_need_vpn, rule.displayName()),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                PackageCache[it]?.takeIf { uid -> uid >= 1000 }
            }.toHashSet().filterNotNull()
            val logicalMode = try {
                LogicalRulePolicy.validatedMode(rule.config)
            } catch (e: Exception) {
                throw IllegalArgumentException("Routing rule ${rule.displayName()}: invalid logical/custom configuration", e)
            }
            if (rule.packages.isNotEmpty() && uidList.isEmpty()) {
                if (logicalMode.isNotEmpty()) error("Logical rule ${rule.displayName()}: selected applications are unavailable")
                Logs.w("Skipping routing rule ${rule.id}: no selected application UID is available")
                continue
            }
            // Commit DNS entries only after the associated traffic rule is accepted.
            val pendingDnsRules = mutableListOf<DNSRule_DefaultOptions>()
            val resolvedOutboundTag = try {
                RouteOutboundPolicy.resolve(rule.outbound, buildSelector, proxy.id, tagMap)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Routing rule ${rule.displayName()}: ${e.message}", e)
            }

            val ruleObj = Rule_DefaultOptions().apply {
                if (uidList.isNotEmpty()) {
                    PackageCache.awaitLoadSync()
                    user_id = uidList
                }
                val domainList = applyManagedRouteConditions(rule, conditions)

                appendRouteDerivedDnsRules(
                    pendingDnsRules, rule, uidList, domainList, isVPN, dnsRouting, bootstrap != null,
                    enableDnsRouting, useFakeDns, resolvedOutboundTag,
                ) { pause ->
                    Logs.w("Pausing DNS target for routing rule ${rule.id}: ${RouteDnsChoice.pauseMessage(pause)}")
                }

                outbound = resolvedOutboundTag

                _hack_custom_config = RouteCustomPolicy.clean(rule.config)
            }

            appendCompiledRouteRule(
                route, userDNSRuleList, rule, ruleObj, logicalMode, resolvedOutboundTag,
                pendingDnsRules, ::generateRuleSet,
            )
        }

        finalizeManagedRouteSrs(route, inbounds, isRootTun, ::generateRuleSet)

        // WireGuard/AmneziaWG are endpoints, not outbounds: without an explicit final the first
        // outbound (direct) would carry all unmatched traffic
        route.final_ = if (defaultOutboundDirect) TAG_DIRECT else TAG_PROXY

        for (freedom in arrayOf(TAG_DIRECT, TAG_BYPASS)) outbounds.add(Outbound().apply {
            tag = freedom
            type = "direct"
        })

        BootstrapDnsPolicy.appendIngressDomains(domainListDNSDirectForce, bypassDNSBeans, dnsServers)

        appendManagedDnsServers(dns, dnsServers, bootstrap)

        dns.final_ = dnsRouting.finalServer
        // Keep the global DNS strategy; matching rules need no duplicate override.
        dns.strategy = defaultDnsStrategy
        dns.optimistic = DnsOptimisticPolicy.options(
            forTest, DataStore.dnsOptimisticWindow
        )
        val dnsTuning = DnsClientTuningPolicy.options(
            forTest, DataStore.dnsQueryTimeout, DataStore.dnsCacheCapacity
        )
        dns.timeout = dnsTuning.timeout
        dns.cache_capacity = dnsTuning.cacheCapacity

        // Explicit DNS rules override automatic route-derived DNS rules.
        // The mandatory server bootstrap rules inserted below retain priority.
        if (!forTest) {
            ManagedDnsRules.appendTo(
                dns, route, routingInputs?.dnsRulesJson ?: "[]", dnsRouting.useRemote, bootstrap != null,
                ::generateRuleSet
            ) { id, reason -> Logs.w("Pausing managed DNS rule $id: ${reason.message}") }
        }

        // dns object user rules
        // Automatic entries are generated only when DNS routing is enabled;
        // explicit per-rule targets remain effective independently of that switch.
        userDNSRuleList.forEach {
            if (!it.checkEmpty()) dns.rules.add(it)
        }

        if (forTest) {
            dns.rules = listOf()
        } else {
            expectedDnsHijackHead = appendManagedBuiltInRoutes(
                route, inboundPlan.entryTags, DnsHijackPolicy.plan(DataStore.hijackDns, needSniff),
                { DataStore.resolveDestination }, { genDomainStrategy(true) }, { DataStore.bypassLanInCore },
            ) ?: expectedDnsHijackHead
            finishManagedDnsRules(dns, useFakeDns, domainListDNSDirectForce)
        }

        if (!forTest) _hack_custom_config = DataStore.globalCustomConfig
    }.let {
        val profileOverride = proxy.requireBean().customConfigJson
        require(!hasAutoSelect || (it._hack_custom_config.isNullOrBlank() && profileOverride.isBlank())) {
            "Auto Select does not support custom configuration overrides"
        }
        val json = serializeManagedConfig(it) { profileOverride }
        val merged = validateManagedConfig(
            json, forTest, forExport, inboundPlan, expectedDnsHijackHead, tunPlan, ipv6Mode,
            { Logs.w("Custom JSON changed the generated DNS Hijacking rule prefix; interception may differ from settings") },
        ) { merged ->
            com.niefigger.hub.database.BackupAssets.withStableAssets {
                ManagedSrsReferences.check(merged, NieFiggerHub.application.externalAssets)
            }
        }
        require(merged.get("endpoints")?.takeIf { it.isJsonArray }?.asJsonArray?.none {
            it.isJsonObject && it.asJsonObject.has(com.niefigger.hub.config.wireguard.proton.ProtonHandshake.KEY)
        } != false) { "HD3 requires a standalone managed profile" }
        ProtonWarpRuntimeFence.check(merged, warpRuntimeChains)
        ConfigBuildResult(
            if (forExport) ProfileJsonNames.export(json, exportNames) else json,
            externalIndexMap,
            proxy.id,
            trafficMap,
            tagMap,
            if (buildSelector) group.id else -1L,
            tunPlan,
            selectorProfileTags.toMap(),
            dependencyIds.toSet(),
            dependencyGroups.toSet(),
            ChainTrafficMappingPolicy.finish(chainTrafficDrafts, merged),
            routingInputs?.id,
            serviceMode,
            userSelectionDigests.toMap()
        )
    }

}

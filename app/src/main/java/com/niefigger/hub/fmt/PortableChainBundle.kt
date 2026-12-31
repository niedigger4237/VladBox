package com.niefigger.hub.fmt

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.config.ConfigBean

/** Versioned, self-contained graph. Node indexes are package-local, never Room IDs.
 * Chain entries appear after their dependencies; order is ingress -> exit.
 */
internal object PortableChainBundle {
    const val PREFIX = "sn://bundle?"
    private const val MAX_NODES = 512
    private const val MAX_HOPS = 256
    private const val MAX_DEPTH = 32
    // The outer compressed JSON limit alone cannot bound the sum of
    // independently compressed member profiles.
    internal const val MAX_MEMBER_BYTES = 16 * 1024 * 1024
    private class MemberBudget {
        private var remaining = MAX_MEMBER_BYTES
        fun charge(size: Int) {
            require(size in 1..remaining) { "SN bundle member data exceeds total size limit" }
            remaining -= size
        }
    }

    data class Imported(val beans: List<AbstractBean>, val chains: List<XrayJsonImport.ImportedChain>)

    /** Match ConfigBuilder's checks for the expanded physical order. */
    private fun validateChain(hops: List<ProxyEntity>) {
        require(hops.none { (it.requireBean() as? ConfigBean)?.let { bean -> com.niefigger.hub.fmt.config.ProtonWarpProfile.isProfile(bean) || com.niefigger.hub.fmt.config.MasqueHandshake.isProfile(bean) } == true }) {
            "Proton over WARP must be used as a standalone managed profile"
        }
        require(hops.none { (it.requireBean() as? ConfigBean)?.type == 0 }) {
            "Full sing-box configurations cannot be used as individual chain hops"
        }
        hops.drop(1).forEach { hop ->
            if (hop.needExternal()) {
                val bean = hop.requireBean()
                require(bean.canMapping() && bean !is HysteriaBean) {
                    "External proxy cannot be safely routed through a preceding proxy"
                }
            }
        }
        ProxyChainTransportPolicy.validate(hops.map { describeChainTransport(it) })
    }

    fun exportGroup(profiles: List<ProxyEntity>, lookup: (Long) -> ProxyEntity?): String =
        if (profiles.any { it.chainBean != null }) export(profiles, lookup)
        else profiles.joinToString("\n") { it.toStdLink(compact = true) }

    fun export(profiles: List<ProxyEntity>, lookup: (Long) -> ProxyEntity?): String {
        require(profiles.isNotEmpty()) { "Empty SN bundle" }
        val nodes = JSONArray()
        val budget = MemberBudget()
        val indexes = mutableMapOf<Long, Int>()
        val local = profiles.associateBy { it.id }
        require(local.size == profiles.size) { "Duplicate SN bundle profile IDs" }
        val expanded = mutableListOf<List<ProxyEntity>>()
        val sizes = mutableListOf<Int>()
        val depths = mutableListOf<Int>()
        val active = mutableSetOf<Long>()
        fun visit(entity: ProxyEntity): Int {
            require(entity.id > 0) { "Save profile before sharing chain" }
            indexes[entity.id]?.let { return it }
            require(active.add(entity.id) && active.size <= MAX_DEPTH + 1) { "Circular or too deeply nested proxy chain" }
            val bean = entity.requireBean()
            val node: JSONObject
            val size: Int
            val depth: Int
            val physical: List<ProxyEntity>
            if (bean is ChainBean) {
                require(bean.customOutboundJson.isBlank() && bean.customConfigJson.isBlank()) {
                    "Chain custom JSON cannot be represented in SN bundle"
                }
                require(bean.proxies.size in 2..MAX_HOPS) { "Invalid chain length" }
                val children = bean.proxies.map { id ->
                    val child = local[id] ?: lookup(id) ?: error("Missing proxy in chain: $id")
                    require(child.id == id) { "Mismatched SN bundle dependency ID" }
                    visit(child)
                }
                size = children.sumOf { sizes[it] }
                depth = 1 + children.maxOf { depths[it] }
                require(size <= MAX_HOPS && depth <= MAX_DEPTH) { "Expanded chain exceeds limits" }
                physical = children.flatMap { expanded[it] }
                validateChain(physical)
                node = JSONObject().put("name", bean.name).put("hops", JSONArray(children))
            } else {
                require(entity.haveLink()) { "Unsupported profile in SN bundle" }
                size = 1
                depth = 0
                physical = listOf(entity)
                node = JSONObject().put("link", bean.toUniversalLinkBounded(budget::charge))
            }
            active.remove(entity.id)
            require(nodes.length() < MAX_NODES) { "Too many SN bundle profiles" }
            val index = nodes.length()
            nodes.put(node); sizes.add(size); depths.add(depth); expanded.add(physical)
            indexes[entity.id] = index
            return index
        }
        profiles.forEach { visit(it) }
        require(profiles.any { it.chainBean != null }) { "SN bundle requires a chain" }
        val json = JSONObject().put("version", 1).put("nodes", nodes)
        return PREFIX + SnPayload.encode(json.toString().toByteArray(Charsets.UTF_8))
    }

    fun parse(link: String): Imported {
        require(link.startsWith(PREFIX)) { "Invalid SN bundle" }
        val reader = JSONTokener(SnPayload.decode(link.substringAfter(PREFIX), true).toString(Charsets.UTF_8))
        val json = reader.nextValue() as? JSONObject ?: error("Invalid SN bundle JSON")
        require(reader.nextClean() == '\u0000') { "Trailing SN bundle JSON data" }
        require(json.keys().asSequence().toSet() == setOf("version", "nodes") && json.opt("version") == 1) {
            "Unsupported SN bundle version"
        }
        val nodes = json.getJSONArray("nodes")
        require(nodes.length() in 1..MAX_NODES) { "Invalid SN bundle size" }
        val budget = MemberBudget()
        val all = mutableListOf<AbstractBean>()
        val beans = mutableListOf<AbstractBean>()
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        val expanded = mutableListOf<List<ProxyEntity>>()
        val sizes = mutableListOf<Int>()
        val depths = mutableListOf<Int>()
        for (i in 0 until nodes.length()) {
            val node = nodes.getJSONObject(i)
            when (node.keys().asSequence().toSet()) {
                setOf("link") -> {
                    val uri = node.opt("link") as? String ?: error("Invalid SN bundle member link")
                    require(!uri.startsWith(PREFIX) && !uri.startsWith("sn://neko")) { "Unsupported SN bundle member" }
                    val bean = parseUniversalBounded(uri, budget::charge)
                    all.add(bean); beans.add(bean); sizes.add(1); depths.add(0)
                    expanded.add(listOf(ProxyEntity().putBean(bean)))
                }
                setOf("name", "hops") -> {
                    val refs = node.getJSONArray("hops")
                    require(refs.length() in 2..MAX_HOPS) { "Invalid SN chain length" }
                    val indexes = (0 until refs.length()).map { j ->
                        val index = refs.get(j)
                        require(index is Int && index in 0 until i) { "Invalid or circular SN chain reference" }
                        index
                    }
                    val size = indexes.sumOf { sizes[it] }
                    val depth = 1 + indexes.maxOf { depths[it] }
                    require(size <= MAX_HOPS && depth <= MAX_DEPTH) { "Expanded chain exceeds limits" }
                    val physical = indexes.flatMap { expanded[it] }
                    validateChain(physical)
                    val chainName = node.opt("name") as? String ?: error("Invalid SN chain name")
                    val source = ChainBean().apply { name = chainName; initializeDefaultValues() }
                    chains.add(XrayJsonImport.ImportedChain(source.name, indexes.map { all[it] }, source))
                    all.add(source); sizes.add(size); depths.add(depth); expanded.add(physical)
                }
                else -> error("Invalid SN bundle node")
            }
        }
        require(beans.isNotEmpty() && chains.isNotEmpty()) { "SN bundle has no chain" }
        return Imported(beans, chains)
    }
}

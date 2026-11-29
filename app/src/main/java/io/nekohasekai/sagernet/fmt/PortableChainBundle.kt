package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.v2ray.XrayJsonImport
import org.json.JSONArray
import org.json.JSONObject

/** Versioned, self-contained graph. Node indexes are package-local, never Room IDs.
 * Chain entries appear after their dependencies; order is ingress -> exit.
 */
internal object PortableChainBundle {
    const val PREFIX = "sn://bundle?"
    private const val MAX_NODES = 512
    private const val MAX_HOPS = 256
    private const val MAX_DEPTH = 32

    data class Imported(val beans: List<AbstractBean>, val chains: List<XrayJsonImport.ImportedChain>)

    fun exportGroup(profiles: List<ProxyEntity>, lookup: (Long) -> ProxyEntity?): String =
        if (profiles.any { it.chainBean != null }) export(profiles, lookup)
        else profiles.joinToString("\n") { it.toStdLink(compact = true) }

    fun export(profiles: List<ProxyEntity>, lookup: (Long) -> ProxyEntity?): String {
        require(profiles.isNotEmpty()) { "Empty SN bundle" }
        val nodes = JSONArray()
        val indexes = mutableMapOf<Long, Int>()
        val local = profiles.associateBy { it.id }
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
            if (bean is ChainBean) {
                require(bean.customOutboundJson.isBlank() && bean.customConfigJson.isBlank()) {
                    "Chain custom JSON cannot be represented in SN bundle"
                }
                require(bean.proxies.size in 2..MAX_HOPS) { "Invalid chain length" }
                val children = bean.proxies.map { id ->
                    visit(local[id] ?: lookup(id) ?: error("Missing proxy in chain: $id"))
                }
                size = children.sumOf { sizes[it] }
                depth = 1 + children.maxOf { depths[it] }
                require(size <= MAX_HOPS && depth <= MAX_DEPTH) { "Expanded chain exceeds limits" }
                node = JSONObject().put("name", bean.name).put("hops", JSONArray(children))
            } else {
                require(entity.haveLink()) { "Unsupported profile in SN bundle" }
                size = 1
                depth = 0
                node = JSONObject().put("link", bean.toUniversalLink())
            }
            active.remove(entity.id)
            require(nodes.length() < MAX_NODES) { "Too many SN bundle profiles" }
            val index = nodes.length()
            nodes.put(node); sizes.add(size); depths.add(depth)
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
        val json = JSONObject(SnPayload.decode(link.substringAfter(PREFIX), true).toString(Charsets.UTF_8))
        require(json.keys().asSequence().toSet() == setOf("version", "nodes") && json.getInt("version") == 1) {
            "Unsupported SN bundle version"
        }
        val nodes = json.getJSONArray("nodes")
        require(nodes.length() in 1..MAX_NODES) { "Invalid SN bundle size" }
        val all = mutableListOf<AbstractBean>()
        val beans = mutableListOf<AbstractBean>()
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        val sizes = mutableListOf<Int>()
        val depths = mutableListOf<Int>()
        for (i in 0 until nodes.length()) {
            val node = nodes.getJSONObject(i)
            when (node.keys().asSequence().toSet()) {
                setOf("link") -> {
                    val uri = node.getString("link")
                    require(!uri.startsWith(PREFIX) && !uri.startsWith("sn://neko")) { "Unsupported SN bundle member" }
                    val bean = parseUniversal(uri)
                    all.add(bean); beans.add(bean); sizes.add(1); depths.add(0)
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
                    val source = ChainBean().apply { name = node.getString("name"); initializeDefaultValues() }
                    chains.add(XrayJsonImport.ImportedChain(source.name, indexes.map { all[it] }, source))
                    all.add(source); sizes.add(size); depths.add(depth)
                }
                else -> error("Invalid SN bundle node")
            }
        }
        require(beans.isNotEmpty() && chains.isNotEmpty()) { "SN bundle has no chain" }
        return Imported(beans, chains)
    }
}

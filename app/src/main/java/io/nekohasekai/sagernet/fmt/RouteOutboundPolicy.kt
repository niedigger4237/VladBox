package io.nekohasekai.sagernet.fmt

/** The default proxy follows Selector. An explicit profile must retain its
 * concrete entry tag; unresolved IDs must never fall through to route.final. */
internal object RouteOutboundPolicy {
    data class Action(val outbound: String?, val action: String?)

    fun validateId(id: Long, explicitExists: (Long) -> Boolean) {
        require(id >= -2L) { "Invalid routing outbound" }
        require(id <= 0L || explicitExists(id)) { "Missing explicit routing proxy: $id" }
    }

    fun resolve(id: Long, selector: Boolean, mainId: Long, tags: Map<Long, String>): String {
        require(id >= -2L) { "Invalid routing outbound" }
        return when (id) {
            0L -> TAG_PROXY
            -1L -> TAG_BYPASS
            -2L -> TAG_BLOCK
            else -> SelectorRoutingPolicy.explicitRouteTag(selector, mainId, id, tags).also {
                require(it.isNotBlank()) { "Missing explicit routing proxy entry: $id" }
                require(it !in setOf(TAG_DIRECT, TAG_BYPASS, TAG_BLOCK) &&
                    (it != TAG_PROXY || !selector)) { "Invalid explicit routing proxy entry: $id" }
            }
        }
    }

    fun action(tag: String): Action {
        require(tag.isNotBlank()) { "Missing routing outbound" }
        return if (tag == TAG_BLOCK) Action(null, "reject") else Action(tag, null)
    }
}

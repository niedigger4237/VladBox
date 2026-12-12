package com.niefigger.hub.database

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.util.serialization.applyDefaultValues

/** One import session; the caller owns the boot fence, Room transaction and notifications. */
internal class ImportedChainInsertion {
    private val ids = java.util.IdentityHashMap<AbstractBean, Long>()
    val created = ArrayList<ProxyEntity>()

    fun insertAll(
        groupId: Long,
        beans: List<AbstractBean>,
        chains: List<XrayJsonImport.ImportedChain>,
        readGroup: (Long) -> ProxyGroup?,
        nextOrder: (Long) -> Long?,
        addProxy: (ProxyEntity) -> Long,
    ) {
        val group = readGroup(groupId) ?: error("Import group not found")
        require(chains.isEmpty() || (group.frontProxy <= 0L && group.landingProxy <= 0L)) {
            "Import chains into a group without front or landing proxies"
        }
        beans.forEach {
            com.niefigger.hub.fmt.internal.AutoSelectAdmission.checkProfile(it)
            require(it !is ChainBean)
        }
        require(chains.none { chain -> chain.hops.any { it is com.niefigger.hub.fmt.internal.AutoSelectBean } })
        AutoSelectTopologyPolicy.requireGroup(group, beans) { null }
        fun insert(bean: AbstractBean): ProxyEntity {
            bean.applyDefaultValues()
            val entity = ProxyEntity(groupId = groupId).apply {
                putBean(bean)
                userOrder = nextOrder(groupId) ?: 1
            }
            entity.id = addProxy(entity)
            created.add(entity)
            return entity
        }
        for (bean in beans) ids[bean] = insert(bean).id
        for (chain in chains) {
            require(chain.hops.size >= 2) { "Incomplete imported proxy chain" }
            val entity = insert(ChainBean().apply {
                name = chain.name
                proxies = chain.hops.map { ids[it] ?: error("Missing imported proxy hop") }
            })
            chain.source?.let { ids[it] = entity.id }
        }
    }
}

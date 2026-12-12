package com.niefigger.hub.database

import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.ChainBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test
import com.esotericsoftware.kryo.io.ByteBufferOutput
import java.io.ByteArrayOutputStream

class BackupProfileGraphTest {
    private fun leaf(id: Long, group: Long = 1L) = ProxyEntity(id = id, groupId = group).putBean(
        VMessBean().apply { name = "Fixture"; serverAddress = "example.org"; serverPort = 443; initializeDefaultValues() })
    private fun chain(id: Long, vararg members: Long) = ProxyEntity(id = id, groupId = 1L).putBean(
        ChainBean().apply { name = "Chain"; proxies = members.toList(); initializeDefaultValues() })

    @Test fun groupRoundTripKeepsSelectorAndBothHops() {
        val original = ProxyGroup(id = 1, name = "Group", isSelector = true, frontProxy = 2, landingProxy = 3)
        val copy = KryoConverters.deserializeBackup(ProxyGroup(), KryoConverters.serialize(original))
        assertEquals(original, copy)
    }

    @Test fun oldGroupFormatKeepsLegacyDefaults() {
        val stream = ByteArrayOutputStream()
        ByteBufferOutput(stream).use {
            it.writeInt(0); it.writeLong(7); it.writeLong(2); it.writeBoolean(false)
            it.writeString("Legacy"); it.writeInt(0); it.writeInt(0)
        }
        val group = KryoConverters.deserializeBackup(ProxyGroup(), stream.toByteArray())
        assertEquals(7L, group.id)
        assertFalse(group.isSelector)
        assertEquals(-1L, group.frontProxy)
        assertEquals(-1L, group.landingProxy)
    }

    @Test fun validNestedChainAndRepeatedMemberPreserveIds() {
        BackupProfileGraph.validate(listOf(leaf(1), leaf(2), chain(3, 1, 2), chain(4, 3, 1)),
            listOf(ProxyGroup(id = 1, isSelector = true, frontProxy = 1, landingProxy = 4)))
    }

    @Test fun missingGroupHopAndChainMemberOrCycleAreRejected() {
        val groups = listOf(ProxyGroup(id = 1))
        for (profiles in listOf(listOf(leaf(1, 99)), listOf(chain(1, 99)),
            listOf(chain(1, 2), chain(2, 1)), listOf(chain(1)))) {
            assertTrue(runCatching { BackupProfileGraph.validate(profiles, groups) }.isFailure)
        }
        assertTrue(runCatching { BackupProfileGraph.validate(listOf(leaf(1)),
            listOf(ProxyGroup(id = 1, frontProxy = 99))) }.isFailure)
    }

    @Test fun thousandsOfGroupsCanShareOneRepeatedChain() {
        val profiles = mutableListOf(leaf(1))
        for (id in 2L..30L) profiles.add(chain(id, id - 1, id - 1))
        val groups = (1L..4096L).map { ProxyGroup(id = it, frontProxy = 30) }
        BackupProfileGraph.validate(profiles, groups)
        profiles.add(ProxyEntity(id = 31, groupId = 4096, type = ProxyEntity.TYPE_AUTO_SELECT,
            autoSelectBean = com.niefigger.hub.fmt.internal.AutoSelectBean()))
        assertThrows(AutoSelectTopologyConflict::class.java) { BackupProfileGraph.validate(profiles, groups) }
    }
}

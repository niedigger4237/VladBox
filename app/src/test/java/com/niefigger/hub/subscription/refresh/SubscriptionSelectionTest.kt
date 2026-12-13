package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.ui.profile.list.SubscriptionProjection
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SubscriptionSelectionTest {
    private val sub = SubscriptionBean().apply { initializeDefaultValues(); type = 0; link = "https://sub.invalid/" }
    private val source = ProxyGroup(id = 7, type = GroupType.SUBSCRIPTION, subscription = sub, name = "Fixture")
    private val local = ProxyGroup(id = 8, ungrouped = true)
    private fun bean(host: String, i: Int = 1) = VMessBean().apply {
        name = "Node$i"
        serverAddress = host
        serverPort = if (i == 2) 8443 else 443
        uuid = "00000000-0000-4000-8000-000000000001"
        alterId = -1
        initializeDefaultValues()
    }
    private val remote = (1..25).map { bean("node$it.nf-fixture.net", it+2) }
    private val all = listOf(bean("127.0.0.1"), bean("127.0.0.1",2)) + remote
    private fun rows(beans: List<VMessBean>) = beans.mapIndexed { i, b ->
        ProxyEntity(id = i+1L, groupId = 7, uuid = UUID(3,i+1L).toString()).putBean(b)
    }

    @Test fun fullImportOf27Keeps25AndProjectsOneOwner() {
        val group = source.copy(id = 0)
        val decision = SubscriptionSelection.decide(group, all, SelectionDefaults())
        assertEquals(SelectionDecision(2,25,false,true,true),decision)
        val saved = mutableListOf<ProxyEntity>()
        SubscriptionInitialPersistence.insert(group, SubscriptionRefreshPolicy.Prepared(
            all.filterNot(SubscriptionSelection::local), emptyList()), SubscriptionRefreshMutation(),
            { 1L }, { 7L }, { row ->
                row.id = saved.size + 1L
                row.uuid = UUID(5,row.id).toString()
                saved.add(row)
                row.id
            }, { saved.size.toLong() })
        assertEquals(25,saved.size)
        val policy = SelectionImport(includeNew = true).policy()
        val members = UserSelectionSnapshot(group,saved).automaticMembers(policy)
        assertEquals(25,members.size)
        assertTrue(members.all { it.choice == UserChoice.AUTOMATIC })
        val profile = ProxyEntity(id = 40, groupId = 8, type = ProxyEntity.TYPE_USER_AUTO_SELECT,
            uuid = UUID(5,40).toString(), selectionName = "Auto Select", tx = 77)
        val owner = UserAutoSelectRow(1,profile.uuid,7L,1,UserAutoSelect(policy,members).encode(),logicalId = 40L)
        val plan = UserRuntimePlan.resolve(profile,owner,local,source,saved)
        assertTrue(plan.native.members.all { it.publicServerOnly })
        val projection = SubscriptionProjection(mapOf(40L to 7L),listOf(profile))
        assertEquals(listOf(profile)+saved,projection.profiles(7,saved))
        assertTrue(projection.profiles(8,listOf(profile)).isEmpty())
        assertEquals(26L,projection.count(7,25))
        assertEquals(0L,projection.count(8,1))
        assertEquals(77L,profile.tx)
    }

    @Test fun policyOverridesAndProviderPrecedence() {
        fun decide(mode: Int, n: Int, loop: Boolean) = SubscriptionSelection.decide(source,
            remote.take(n) + if (loop) all.take(2) else emptyList(),SelectionDefaults(mode))
        assertFalse(decide(1,2,false).create)
        assertTrue(decide(2,2,false).create)
        for (n in 0..1) assertFalse(decide(1,n,true).clean)
        assertFalse(decide(3,25,true).clean)
        assertFalse(decide(3,25,true).create)
        val providers = all + listOf(AutoSelectBean(),AutoSelectBean())
        assertFalse(SubscriptionSelection.decide(source, providers, SelectionDefaults()).create)
        SelectionOverride(4,2).applyTo(sub)
        val forced = SubscriptionSelection.decide(source, providers, SelectionDefaults())
        assertTrue(forced.create)
        assertFalse(forced.clean)
        sub.generalSelection = UUID(3,77).toString()
        assertFalse(decide(2,25,true).create)
        sub.selectionMode = 3
        assertFalse(decide(2,25,true).clean)
    }

    @Test fun identityAndOverrideSurviveBackupAndRename() {
        sub.generalSelection = UUID(9,1).toString()
        sub.responseFormat = SubscriptionBean.FORMAT_XRAY_JSON
        SelectionOverride(2,2).applyTo(sub)
        val copy = KryoConverters.deserializeBackup(ProxyGroup(), KryoConverters.serialize(source))
        copy.name = "Different"
        assertEquals(sub.generalSelection,copy.subscription!!.generalSelection)
        assertEquals(sub.responseFormat,copy.subscription!!.responseFormat)
        assertEquals(SelectionDefaults(2,false),SelectionDefaults().effective(copy.subscription!!))
        assertFalse(SubscriptionSelection.decide(copy,all,SelectionDefaults()).create)
    }

    @Test fun protectedRowsRemainAndCleanupIsIdempotent() {
        val old = rows(all)
        val change = LoopbackCleanup.prepare(old,all,true) { it.id == 2L }
        assertEquals(listOf(2L),change.retained.map { it.id })
        assertEquals(listOf(1L),change.plan.removed.map { it.id })
        assertEquals(25,change.plan.entries.size)
        val next = LoopbackCleanup.prepare(old.drop(2),all,true) { false }
        assertEquals(0,next.removed)
        assertTrue(next.plan.entries.all { it.previous != null })
        assertEquals(27,LoopbackCleanup.prepare(old.drop(2),all,false) { false }.plan.entries.size)
    }

    @Test fun onlyManagedPhysicalLoopbackIsRemoved() {
        for (host in listOf("127.0.0.1","127.255.0.2","::1","[::1]","0:0:0:0:0:0:0:1",
            "::ffff:127.0.0.2","LOCALHOST.","localhost")) assertTrue(host,SubscriptionSelection.local(bean(host)))
        for (host in listOf("192.168.0.1","10.1.1.1","172.16.0.1","fd00::1","localhost.invalid"))
            assertFalse(host,SubscriptionSelection.local(bean(host)))
        assertFalse(SubscriptionSelection.local(SOCKSBean().apply { serverAddress = "localhost" }))
        assertFalse(SubscriptionSelection.local(bean("localhost").apply { customConfigJson = "{}" }))
    }

    @Test fun disabledGlobalWinsAndLocalOverridesSurviveCleanup() {
        SelectionOverride(4,1).applyTo(sub)
        val off = SubscriptionSelection.decide(source,all,SelectionDefaults(3))
        assertFalse(off.clean || off.create)
        val previous = rows(all)
        previous.first().requireBean().customOutboundJson = "{}"
        val cleanup = LoopbackCleanup.prepare(previous,all,true) { false }
        assertEquals(1L,cleanup.retained.single().id)
        assertEquals(2L,cleanup.plan.removed.single().id)
        sub.generalSelection = UUID(5,53).toString()
        assertTrue(SubscriptionSelection.decide(source,remote,SelectionDefaults(),true).clean)
    }

    @Test fun thematicAndDetachedOwnersKeepTheirStorageIdentity() {
        val owners = (1L..3L).map { ProxyEntity(id = it,groupId = 8,type = ProxyEntity.TYPE_USER_AUTO_SELECT) }
        val view = SubscriptionProjection(mapOf(1L to 7L,2L to 7L),owners.take(2))
        assertEquals(owners.take(2),view.profiles(7,emptyList()))
        assertSame(owners.last(),view.profiles(8,owners).single())
        assertEquals(listOf(source),view.visible(listOf(local,source)) { 2L })
        assertEquals(listOf(local,source),view.visible(listOf(local,source)) { 3L })
    }
}

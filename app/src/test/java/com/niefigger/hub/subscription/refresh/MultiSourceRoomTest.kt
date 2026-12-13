package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.bg.ProcessRuntimeState
import com.niefigger.hub.bg.BaseService
import android.app.Application
import android.content.Context
import com.niefigger.hub.GroupType
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.subscription.http.SubscriptionAcquisition
import com.niefigger.hub.ui.profile.list.SubscriptionProjection
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class MultiSourceRoomTest {
    @Before fun setup() {
        ReflectionHelpers.callInstanceMethod<Unit>(NieFiggerHub(), "attachBaseContext",
            ReflectionHelpers.ClassParameter.from(Context::class.java, RuntimeEnvironment.getApplication()))
        // Give each scenario an already migrated route snapshot. Robolectric cannot fsync a directory.
        val route = RouteProfiles.Snapshot("default", "Default", emptyList(), "proxy", "remote")
        NieFiggerHub.application.filesDir.resolve("routing_profiles_v2.json").writeText(
            RouteProfiles.encodeBackup(RouteProfiles.Backup("default", listOf(route))))
        HubDatabase.instance.runInTransaction {
            HubDatabase.proxyDao.reset()
            HubDatabase.groupDao.reset()
        }
    }

    private val sizes = listOf(25, 18, 32)
    private val local = listOf(listOf("127.0.0.1:443","127.0.0.1:8443"),
        listOf("127.9.8.7:333","[::1]:443","LOCALHOST.:444"), listOf("[::ffff:127.0.0.1]:8000"))

    private suspend fun save(n: Int, id: Long = 0, defaults: SelectionDefaults = SelectionDefaults()): RawUpdater.Receipt {
        val group = if (id == 0L) ProxyGroup(name = "Same", type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().apply {
                initializeDefaultValues()
                type = 0
                link = "https://fixture.invalid/$n"
                forceResolve = true
                deduplication = true
            }) else requireNotNull(HubDatabase.groupDao.getById(id))
        val sub = requireNotNull(group.subscription)
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it+1).toByte() })
        val endpoints = (1..sizes[n]).map { "node$it.s$n.nf-fixture.net:443" } + local[n]
        val text = endpoints.mapIndexed { i, endpoint ->
            val transport = if (i % 2 == 0) "tcp" else "grpc&serviceName=echo"
            "vless://00000000-0000-4000-8000-000000000001@$endpoint?type=$transport&security=reality&pbk=$key&sid=abcd&sni=site.nf-fixture.net&fp=firefox&encryption=none#Node$i"
        }.joinToString("\n")
        val parsed = requireNotNull(RawUpdater.parseRaw(if (n == 0) text else Base64.getEncoder().encodeToString(text.toByteArray())))
        assertEquals(endpoints.size, parsed.size)
        assertTrue(parsed.all { it is VMessBean && it.isVLESS && it.realityPubKey == key })
        val loaded = SubscriptionAcquisition.Loaded(parsed, null)
        val prepared = SubscriptionPreparation.prepare(parsed, group, sub) { physical, _ ->
            assertEquals(sizes[n], physical.size)
        }
        return if (id == 0L) RawUpdater.persistNew(group, loaded, prepared, SelectionOverride(0,0), defaults)
            else RawUpdater.persistRefresh(group, sub, loaded, prepared, true, group.name, sub.link, defaults)
    }

    @Test fun threeSources() = runBlocking {
        val storage = HubDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
        val receipts = sizes.indices.map { save(it) }
        assertEquals(listOf(2,3,1), receipts.map { it.excluded })
        assertTrue(receipts.none { it.fallback })
        val owners = HubDatabase.instance.userAutoSelectDao().all()
        assertEquals(3, owners.size)
        assertEquals(3, owners.distinctBy { it.uuid }.size)
        assertEquals(3, owners.distinctBy { it.logicalId }.size)
        assertEquals(3, owners.distinctBy { it.sourceId }.size)
        // A separate connection cannot see uncommitted rows or reuse the Room object cache.
        val path = requireNotNull(HubDatabase.instance.openHelper.readableDatabase.path)
        android.database.sqlite.SQLiteDatabase.openDatabase(path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT uuid FROM user_auto_select ORDER BY id", null).use { cursor ->
                assertEquals(owners.map { it.uuid }, buildList { while (cursor.moveToNext()) add(cursor.getString(0)) })
            }
        }
        val records = SelectionBackup.encode(HubDatabase.proxyDao.getAll(), HubDatabase.groupDao.allGroups(), owners)
        val restored = SelectionBackup.decode(org.json.JSONArray(records), HubDatabase.proxyDao.getAll().filter {
            it.type != ProxyEntity.TYPE_USER_AUTO_SELECT
        }, HubDatabase.groupDao.allGroups())
        HubDatabase.instance.runInTransaction {
            HubDatabase.proxyDao.deleteByGroup(storage)
            HubDatabase.proxyDao.insert(restored.logical)
            UserAutoSelectStore.installCheckpoint(restored.owners)
        }
        repeat(2) { pass ->
            val projection = SubscriptionProjection.read()
            assertTrue(projection.profiles(storage, HubDatabase.proxyDao.getByGroup(storage)).isEmpty())
            val ids = mutableSetOf<Long>()
            owners.forEachIndexed { n, owner ->
                val source = requireNotNull(owner.sourceId)
                val group = requireNotNull(HubDatabase.groupDao.getById(source))
                assertEquals(owner.uuid, group.subscription!!.generalSelection)
                val report = receipts[n].report.summary(source, receipts[n])
                assertTrue(report.contains("creationResult=CREATED"))
                assertFalse(report.contains(owner.uuid) || report.contains("fixture") || report.contains("://"))
                if (pass == 0) println(report)
                val rows = HubDatabase.proxyDao.getByGroup(source)
                assertEquals(sizes[n], rows.size)
                val visible = projection.profiles(source, rows)
                assertEquals(sizes[n]+1, visible.size)
                assertEquals(owner.logicalId, visible.first().id)
                val runtime = UserAutoSelectStore.runtime(visible.first())
                assertEquals(rows.map { it.id }.toSet(), runtime.dependencies)
                assertTrue(runtime.dependencies.all { ids.add(it) })
                if (pass == 0) assertNull(save(n, source).result)
            }
            assertEquals(75, ids.size)
        }
    }
    @Test fun rollbackSecondOwnerThenCleanAfterStop() = runBlocking {
        val db = HubDatabase.instance
        val first = requireNotNull(save(0).result?.profile)
        db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER deny_owner BEFORE INSERT ON user_auto_select
            BEGIN SELECT RAISE(ABORT, 'test'); END""")
        val failed = try { save(1) } finally { db.openHelper.writableDatabase.execSQL("DROP TRIGGER deny_owner") }
        assertTrue(failed.fallback)
        val id = HubDatabase.groupDao.allGroups().single {
            it.type == GroupType.SUBSCRIPTION && it.subscription!!.generalSelection.isEmpty()
        }.id
        assertEquals(21L, HubDatabase.proxyDao.countByGroup(id))
        assertEquals(first.uuid, db.userAutoSelectDao().all().single().uuid)
        ProcessRuntimeState.serviceState = BaseService.State.Connected
        val deferred = try { save(1,id) } finally { ProcessRuntimeState.serviceState = BaseService.State.Stopped }
        assertEquals(3, deferred.retained)
        assertTrue(deferred.report.summary(id, deferred).contains("ACTIVE_SERVICE"))
        val resumed = save(1,id)
        assertEquals(3, resumed.removed)
        assertEquals(18L, HubDatabase.proxyDao.countByGroup(id))
        assertEquals(2, db.userAutoSelectDao().all().size)
    }

    @Test fun concurrentImportsForeignReferenceAndDeletion() = runBlocking {
        val profiles = sizes.indices.map { async(Dispatchers.Default) { requireNotNull(save(it).result?.profile) } }.awaitAll()
        val dao = HubDatabase.instance.userAutoSelectDao()
        val sources = profiles.map { requireNotNull(dao.find(it.uuid)?.sourceId) }
        assertEquals(3, sources.distinct().size)
        val group = requireNotNull(HubDatabase.groupDao.getById(sources[1]))
        group.subscription!!.generalSelection = profiles.first().uuid
        HubDatabase.groupDao.updateGroup(group)
        val repaired = save(1, group.id)
        assertTrue(repaired.report.invalid)
        val replacement = requireNotNull(repaired.result?.profile)
        assertEquals(2, dao.subscribers(group.id).size)
        assertEquals(2, SubscriptionProjection.rows(group.id).count { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT })
        HubDatabase.instance.runInTransaction {
            UserAutoSelectStore.markDeleted(listOf(replacement))
            HubDatabase.proxyDao.deleteProxy(replacement)
        }
        assertNull(save(1,group.id).result)
        assertEquals(1, dao.subscribers(group.id).size)
        for (i in listOf(0,2)) assertEquals(profiles[i].uuid, dao.subscribers(sources[i]).single())
    }

    @Test fun rememberedConsentAndOverrides() {
        val old = NieFiggerHub.application.getSharedPreferences("selection_import", 0)
        assertEquals(SelectionDefaults(), SelectionDefaults.read())
        old.edit().putBoolean("create", false).commit()
        val explicit = SubscriptionBean().apply { selectionMode = SelectionDefaults.ALWAYS }
        assertEquals(SelectionDefaults.OFF, SelectionDefaults.read().effective(explicit).mode)
        old.edit().putBoolean("create", true).commit()
        assertEquals(SelectionDefaults(SelectionDefaults.ALWAYS, true), SelectionDefaults.read())
        SelectionDefaults(SelectionDefaults.ALWAYS, false).save()
        assertEquals(SelectionDefaults(SelectionDefaults.ALWAYS, false), SelectionDefaults.read())
        SelectionDefaults().save()
        assertEquals(SelectionDefaults(), SelectionDefaults.read())
        explicit.selectionMode = SelectionDefaults.OFF
        assertEquals(SelectionDefaults.OFF, SelectionDefaults.read().effective(explicit).mode)
    }

    @Test fun missingAutomaticCohortRetainsOwnerAndRestoresRuntime() = runBlocking {
        val profile = requireNotNull(save(2).result?.profile)
        val id = requireNotNull(HubDatabase.instance.userAutoSelectDao().find(profile.uuid)?.sourceId)
        HubDatabase.proxyDao.deleteByGroup(id)
        val receipt = save(2, id)
        assertTrue(receipt.report.recovered)
        assertEquals(1, HubDatabase.instance.userAutoSelectDao().subscribers(id).size)
        assertEquals(32, UserAutoSelectStore.runtime(profile).dependencies.size)
    }

    @Test fun inheritedDisableThenEnableAllSources() = runBlocking {
        val disabled = SelectionDefaults(SelectionDefaults.OFF, false)
        for (n in sizes.indices) assertNull(save(n, defaults = disabled).result)
        val groups = HubDatabase.groupDao.allGroups().filter { it.type == GroupType.SUBSCRIPTION }
        assertEquals(81, groups.sumOf { HubDatabase.proxyDao.countByGroup(it.id).toInt() })
        val updates = groups.mapIndexed { n, g -> save(n, g.id, SelectionDefaults(SelectionDefaults.ALWAYS)) }
        assertEquals(6, updates.sumOf { it.removed })
        assertEquals(3, updates.map { requireNotNull(it.result?.profile).id }.distinct().size)
        assertEquals(75, groups.sumOf { HubDatabase.proxyDao.countByGroup(it.id).toInt() })
    }
}

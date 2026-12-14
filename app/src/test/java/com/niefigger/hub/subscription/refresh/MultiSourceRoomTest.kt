package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.bg.ProcessRuntimeState
import com.niefigger.hub.bg.BaseService
import android.app.Application
import android.content.Context
import com.niefigger.hub.GroupType
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.AutoSelectRuntime
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.json.JSONArray
import org.json.JSONObject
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
    private val owners get() = HubDatabase.instance.userAutoSelectDao()
    private fun subscription(profile: ProxyEntity) =
        HubDatabase.groupDao.getById(owners.find(profile.uuid)!!.sourceId!!)!!

    @Test fun movedGeneralAndDetachedCopies() = runBlocking {
        val basic = HubDatabase.groupDao.createGroup(ProxyGroup(name = "Original"))
        val profile = save(0).result!!.profile!!
        assertEquals(basic, profile.groupId)
        val source = subscription(profile)
        val target = HubDatabase.groupDao.createGroup(ProxyGroup(name = "Moved"))
        val copy = UserAutoSelectStore.transfer(UserAutoSelectStore.form(profile.id),
            basic, SelectionTransfer.COPY, profile.displayName())
        val snapshot = UserAutoSelectStore.candidates(source.id)
        val model = snapshot.select(SelectionImport().policy(), snapshot.eligible().values.take(2), emptySet())
        val manual = UserAutoSelectStore.create(source.id, model, basic).toString()
        UserAutoSelectStore.transfer(UserAutoSelectStore.form(profile.id), target, SelectionTransfer.MOVE, "")
        val deleted = GroupRemoval.delete(source.id)
        assertEquals(setOf(basic, target), deleted.reload)
        assertEquals(1, deleted.ids.count { it == profile.id })
        assertNull(owners.find(profile.uuid))
        for (key in listOf(copy.uuid, manual)) {
            val row = owners.find(key)!!
            assertNull(row.sourceId)
            assertEquals(key, HubDatabase.proxyDao.getById(row.logicalId!!)!!.uuid)
        }
        val path = HubDatabase.instance.openHelper.readableDatabase.path!!
        android.database.sqlite.SQLiteDatabase.openDatabase(path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
            for (table in listOf("proxy_entities", "user_auto_select")) {
                db.rawQuery("SELECT uuid FROM $table WHERE uuid=?", arrayOf(profile.uuid)).use {
                    assertFalse(it.moveToFirst())
                }
            }
        }
    }

    @Test fun batchWithSharedStorageAndOtherSource() = runBlocking {
        val (a,b,c) = sizes.indices.map { save(it).result!!.profile!! }
        val storage = HubDatabase.groupDao.getById(a.groupId)!!
        val groups = listOf(subscription(a), subscription(b))
        assertTrue(runCatching {
            val unsafe = groups + storage
            GroupRemoval.delete(unsafe, unsafe.map { it.id })
        }.isFailure)
        DataStore.selectedProxy = c.id
        val deleted = GroupRemoval.delete(groups, groups.map { it.id })
        assertEquals(setOf(storage.id), deleted.reload)
        assertEquals(listOf(c.uuid), owners.all().map { it.uuid })
        assertEquals(c.id, DataStore.selectedProxy)
        val both = listOf(storage, subscription(c), storage)
        val final = GroupRemoval.delete(both, both.map { it.id })
        assertEquals(1, final.ids.count { it == c.id })
        assertTrue(final.reload.isEmpty())
        assertTrue(owners.all().isEmpty())
        assertTrue(HubDatabase.proxyDao.getAll().isEmpty())
        assertEquals(0L, DataStore.selectedProxy)
    }

    @Test fun foreignOrMissingOwnerCannotAuthorizeDeletion() = runBlocking {
        val (a,b,c) = sizes.indices.map { save(it).result!!.profile!! }
        for ((profile, key) in listOf(a to c.uuid, b to java.util.UUID.randomUUID().toString())) {
            val source = subscription(profile)
            source.subscription!!.generalSelection = key
            HubDatabase.groupDao.updateGroup(source)
            GroupRemoval.delete(source.id)
            assertNull(owners.find(profile.uuid)!!.sourceId)
            assertNotNull(HubDatabase.proxyDao.getById(profile.id))
            assertNotNull(subscription(c))
        }
        assertEquals(3, owners.all().size)
    }

    @Test fun routeConflictAndFailedDeletePreserveWholeGraph() = runBlocking {
        val profile = save(0).result!!.profile!!
        val source = subscription(profile)
        val db = HubDatabase.instance
        val before = HubDatabase.proxyDao.getAll().map { it.id }.toSet()
        DataStore.selectedProxy = profile.id
        fun preserved() {
            assertEquals(before, HubDatabase.proxyDao.getAll().map { it.id }.toSet())
            assertEquals(profile.uuid, subscription(profile).subscription!!.generalSelection)
            assertEquals(profile.id, DataStore.selectedProxy)
        }
        val rule = HubDatabase.rulesDao.createRule(RuleEntity(name = "Dependency", enabled = true, outbound = profile.id))
        try {
            val error = runCatching { GroupRemoval.delete(source.id) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException && error.message.orEmpty().contains("Dependency"))
            preserved()
        } finally { HubDatabase.rulesDao.deleteById(rule) }
        db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER deny_delete BEFORE DELETE ON proxy_groups
            BEGIN SELECT RAISE(ABORT, 'rollback'); END""")
        try {
            assertTrue(runCatching { GroupRemoval.delete(source.id) }.isFailure)
            preserved()
        } finally { db.openHelper.writableDatabase.execSQL("DROP TRIGGER deny_delete") }
        GroupRemoval.delete(source.id)
        assertNull(owners.find(profile.uuid))
    }

    @Test fun clearPreservesGeneralAndLateRefreshCannotResurrectSource() = runBlocking {
        val profile = save(0).result!!.profile!!
        val source = subscription(profile)
        assertTrue(GroupRemoval.clear(profile.groupId).isEmpty())
        assertEquals(sizes[0], GroupRemoval.clear(source.id).size)
        assertEquals(source.id, subscription(profile).id)
        val sub = source.subscription!!
        val beans = requireNotNull(RawUpdater.parseRaw("socks://example.invalid:1080#Late"))
        val loaded = SubscriptionAcquisition.Loaded(beans, null)
        val prepared = SubscriptionPreparation.prepare(beans, source, sub) { _, _ -> }
        val ready = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val late = async(Dispatchers.Default) {
            ready.complete(Unit)
            proceed.await()
            runCatching {
                RawUpdater.persistRefresh(source, sub, loaded, prepared, true, source.name, sub.link, noCreate)
            }
        }
        ready.await()
        GroupRemoval.delete(source.id)
        proceed.complete(Unit)
        assertEquals("Subscription group no longer exists", late.await().exceptionOrNull()?.message)
        assertNull(HubDatabase.groupDao.getById(source.id))
        assertTrue(owners.all().isEmpty())
        assertTrue(HubDatabase.proxyDao.getAll().isEmpty())
    }

    @Test fun removeGeneralFromUngrouped() = runBlocking {
        val storage = HubDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
        val profile = save(0).result!!.profile!!
        val dao = HubDatabase.instance.userAutoSelectDao()
        val source = dao.find(profile.uuid)!!.sourceId!!
        assertEquals(storage, profile.groupId)
        DataStore.selectedProxy = profile.id
        GroupRemoval.delete(source)
        assertNull(HubDatabase.proxyDao.getById(profile.id))
        assertNull(dao.find(profile.uuid))
        assertEquals(0L, DataStore.selectedProxy)
        assertNotNull(HubDatabase.groupDao.getById(storage))
    }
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
        repeat(11) { pass ->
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
                if (pass < 10) {
                    val update = save(n, source)
                    assertNull(update.result)
                    assertFalse(update.fallback)
                    assertEquals(local[n].size, update.excluded)
                    assertEquals(0, update.removed)
                }
            }
            assertEquals(75, ids.size)
        }
        // A fresh Room instance must reconstruct the full plan without any in-memory links.
        val reopened = androidx.room.Room.databaseBuilder(NieFiggerHub.application, HubDatabase::class.java, path)
            .allowMainThreadQueries().setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE).build()
        try {
            val recovered = reopened.userAutoSelectDao().all()
            assertEquals(owners.map { it.uuid }, recovered.map { it.uuid })
            for ((n, owner) in recovered.withIndex()) {
                val source = requireNotNull(reopened.groupDao().getById(requireNotNull(owner.sourceId)))
                val profile = requireNotNull(reopened.proxyDao().getById(requireNotNull(owner.logicalId)))
                val destination = requireNotNull(reopened.groupDao().getById(profile.groupId))
                assertEquals(owner.uuid, source.subscription!!.generalSelection)
                val runtime = UserRuntimePlan.resolve(profile, owner, destination, source, reopened.proxyDao().getByGroup(source.id))
                assertEquals(sizes[n], runtime.dependencies.size)
            }
        } finally {
            reopened.close()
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

    private fun source(n: Int) = ProxyGroup(name = "Same", type = GroupType.SUBSCRIPTION,
        subscription = SubscriptionBean().apply {
            initializeDefaultValues()
            link = "https://fixture.invalid/$n"
            deduplication = true
        })

    private val noCreate = SelectionDefaults(SelectionDefaults.OFF, true)

    private suspend fun importBody(group: ProxyGroup, body: String, policy: SelectionDefaults = noCreate): RawUpdater.Receipt {
        val sub = requireNotNull(group.subscription)
        val beans = requireNotNull(RawUpdater.parseRaw(body))
        val loaded = SubscriptionAcquisition.Loaded(beans, null)
        val prepared = SubscriptionPreparation.prepare(beans, group, sub) { _, _ -> error("Unexpected DNS") }
        return if (group.id == 0L) RawUpdater.persistNew(group, loaded, prepared, null, policy)
        else RawUpdater.persistRefresh(group, sub, loaded, prepared, true, group.name, sub.link, policy)
    }

    private fun outbound(tag: String, host: String, port: Int = 443) = JSONObject()
        .put("protocol", "vless").put("tag", tag)
        .put("settings", JSONObject().put("address", host).put("port", port)
            .put("id", "00000000-0000-4000-8000-000000000001").put("encryption", "none"))

    private fun document(n: Int, round: Int): JSONObject {
        val members = JSONArray()
        for (tag in listOf("lte-1","lte-2","nl-1","nl-2","de-1"))
            members.put(outbound(tag, "$tag.s$n.nf-fixture.net", 443 + round))
        val groups = JSONArray()
        val rules = JSONArray()
        val selectors = linkedMapOf("LTE" to "lte-", "Netherlands" to "nl-", "Germany" to "de-")
        val names = selectors.keys.toList()
        for (name in if (round % 2 == 0) names else names.reversed()) {
            groups.put(JSONObject().put("tag", name).put("selector", JSONArray().put(selectors.getValue(name)))
                .put("strategy", JSONObject().put("type", when (name) {
                    "LTE" -> "leastPing"
                    "Netherlands" -> "roundRobin"
                    else -> "random"
                })))
            rules.put(JSONObject().put("balancerTag", name))
        }
        return JSONObject().put("outbounds", members)
            .put("routing", JSONObject().put("balancers", groups).put("rules", rules))
            .put("observatory", JSONObject().put("subjectSelector", JSONArray().put("lte-"))
                .put("probeURL", "https://www.gstatic.com/generate_204"))
    }

    private fun providerBody(n: Int, round: Int): String {
        val localHost = listOf("127.12.7.8","::1","::ffff:127.0.0.1","LocalHost.")[round % 4]
        val body = JSONArray().put(document(n, round))
            .put(outbound("loop-$round", localHost, 9000 + round).put("remarks", "Renamed $round"))
            .put(outbound("regular", "ordinary.s$n.nf-fixture.net")).toString()
        return if (n == 1) Base64.getEncoder().encodeToString(body.toByteArray()) else body
    }

    private fun verifyProvider(sourceId: Long, n: Int, round: Int): Map<String, Pair<Long, String>> {
        val rows = SubscriptionProjection.rows(sourceId)
        assertTrue(rows.all { it.groupId == sourceId })
        assertEquals(4, rows.size)
        assertEquals("ordinary.s$n.nf-fixture.net", rows.single { !it.isAutoGroup() }.requireBean().serverAddress)
        val memberships = mapOf("LTE" to listOf("lte-1","lte-2"), "Netherlands" to listOf("nl-1","nl-2"),
            "Germany" to listOf("de-1"))
        val profiles = rows.filter { it.type == ProxyEntity.TYPE_AUTO_SELECT }
        assertEquals(memberships.keys, profiles.map { it.displayName() }.toSet())
        return profiles.associate { profile ->
            val name = profile.displayName()
            val bean = requireNotNull(profile.autoSelectBean)
            val plan = AutoSelectValidator.validate(bean)
            assertEquals(memberships.getValue(name), plan.members.map { it.tag })
            assertEquals(name == "LTE", plan.observer != null)
            val native = AutoSelectRuntime.generate(bean, profile.id, "proxy", mutableListOf(), false, false, "")
            assertEquals(memberships.getValue(name).map { "$it.s$n.nf-fixture.net" },
                native.ingress.map { it.serverAddress })
            assertTrue(native.ingress.all { it.serverPort == 443 + round })
            assertNotNull(UserSelectionSnapshot.identity(profile.uuid))
            if (round > 0) assertEquals(profile.id * 10, profile.rx)
            name to (profile.id to profile.uuid)
        }
    }

    private fun restoreProviderBackup() {
        val profiles = HubDatabase.proxyDao.getAll().map { KryoConverters.deserializeBackup(ProxyEntity(), KryoConverters.serialize(it)) }
        val groups = HubDatabase.groupDao.allGroups().map { KryoConverters.deserializeBackup(ProxyGroup(), KryoConverters.serialize(it)) }
        HubDatabase.instance.runInTransaction {
            HubDatabase.proxyDao.reset()
            HubDatabase.groupDao.reset()
            HubDatabase.groupDao.insert(groups)
            HubDatabase.proxyDao.insert(profiles)
        }
    }

    @Test fun threeProvidersKeepDistinctXrayGroupsAcrossTenRefreshes() = runBlocking {
        val storage = HubDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
        val groups = sizes.indices.map { n ->
            val group = source(n)
            val receipt = importBody(group, providerBody(n, 0))
            assertEquals(1, receipt.excluded)
            assertNull(receipt.result)
            assertEquals(3, receipt.mutation.providerMembers.size)
            group.id
        }
        val original = groups.mapIndexed { n, id -> verifyProvider(id, n, 0) }
        val identities = original.flatMap { it.values }
        assertEquals(9, identities.distinctBy { it.first }.size)
        assertEquals(9, identities.distinctBy { it.second }.size)
        for ((id, _) in identities) HubDatabase.proxyDao.addTraffic(id, id * 10, 0)
        for (round in 1..10) {
            if (round == 5) restoreProviderBackup()
            groups.forEachIndexed { n, id ->
                val group = requireNotNull(HubDatabase.groupDao.getById(id))
                val receipt = importBody(group, providerBody(n, round))
                assertEquals(1, receipt.excluded)
                assertEquals(0, receipt.removed)
                assertFalse(receipt.fallback)
                assertEquals(original[n], verifyProvider(id, n, round))
                if (round == 10) println(receipt.report.summary(id, receipt))
            }
            assertTrue(SubscriptionProjection.rows(storage).isEmpty())
            assertTrue(HubDatabase.instance.userAutoSelectDao().all().isEmpty())
        }
    }

    @Test fun separateDocumentsWithIdenticalSettingsKeepProviderNames() = runBlocking {
        val group = source(0)
        val doc = document(0, 0)
        val routing = doc.getJSONObject("routing")
        for (field in listOf("balancers", "rules")) {
            val array = routing.getJSONArray(field)
            while (array.length() > 1) array.remove(1)
        }
        val a = doc.put("remarks", "Primary")
        val b = JSONObject(a.toString()).apply { remove("remarks"); put("ps", "Alternate") }
        importBody(group, JSONArray().put(a).put(b).toString())
        val before = SubscriptionProjection.rows(group.id).associate { it.displayName() to it.id }
        assertEquals(setOf("Primary","Alternate"), before.keys)
        importBody(group, JSONArray().put(b).put(a).toString())
        assertEquals(before, SubscriptionProjection.rows(group.id).associate { it.displayName() to it.id })
        for (id in before.values) HubDatabase.proxyDao.addTraffic(id, id * 3, 0)
        fun changePort(doc: JSONObject, port: Int) {
            doc.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings").put("port", port)
        }
        changePort(b, 8443)
        importBody(group, JSONArray().put(a).put(b).toString())
        changePort(a, 8443)
        changePort(b, 443)
        importBody(group, JSONArray().put(b).put(a).toString())
        for (row in SubscriptionProjection.rows(group.id)) {
            val name = row.displayName()
            assertEquals(before.getValue(name), row.id)
            assertEquals(row.id * 3, row.rx)
            val member = AutoSelectValidator.validate(requireNotNull(row.autoSelectBean)).members.first()
            assertEquals(if (name == "Primary") 8443 else 443, member.proxy.serverPort)
        }
    }

    @Test fun legacyThematicOwnerCleansOnlyItsOwnSourceAndRetainsExclusions() = runBlocking {
        val storage = HubDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
        val group = source(2)
        val other = source(1)
        fun links(round: Int) = (listOf("127.0.0.1:${443 + round}#LTE$round","localhost:${8443 + round}#Netherlands$round") +
            (1..(3 + round)).map { "remote$it.nf-fixture.net:443#Server$it" }).joinToString("\n") {
            "vless://00000000-0000-4000-8000-000000000001@$it"
        }
        importBody(group, links(0))
        assertEquals(5L, HubDatabase.proxyDao.countByGroup(group.id))
        val snapshot = UserAutoSelectStore.candidates(group.id)
        val ids = snapshot.eligible().entries.sortedBy { it.key }
        val model = snapshot.select(SelectionImport().policy(), ids.take(2).map { it.value }, setOf(ids.last().value))
        val owner = UserAutoSelectStore.create(group.id, model, storage)
        val first = importBody(group, links(1))
        assertEquals(2, first.removed)
        assertEquals(2, first.excluded)
        assertTrue(group.subscription!!.generalSelection.isEmpty())
        assertNull(first.result)
        val unrelated = importBody(other, links(0))
        assertEquals(0, unrelated.excluded)
        assertTrue(unrelated.report.summary(other.id, unrelated).contains("cleanup=NO_USABLE_REPLACEMENT"))
        assertEquals(5L, HubDatabase.proxyDao.countByGroup(other.id))
        for (round in 2..10) {
            val receipt = importBody(group, links(round))
            assertEquals(2, receipt.excluded)
            assertEquals(0, receipt.removed)
            assertEquals(3L + round, HubDatabase.proxyDao.countByGroup(group.id))
            val profile = SubscriptionProjection.rows(group.id).single { it.isAutoGroup() }
            assertEquals(owner.toString(), profile.uuid)
            assertEquals(ids.take(2).map { it.key }.toSet(), UserAutoSelectStore.runtime(profile).dependencies)
            assertTrue(SubscriptionProjection.rows(storage).isEmpty())
        }
        assertEquals(model, UserAutoSelectStore.read(owner).model)
        importBody(group, links(10), noCreate.copy(clean = false))
        assertEquals(15L, HubDatabase.proxyDao.countByGroup(group.id))
        val broken = importBody(group, links(10).replace("remote", "rotated"))
        assertTrue(broken.fallback)
        assertEquals(0, broken.removed)
        assertEquals(15L, HubDatabase.proxyDao.countByGroup(group.id))
        assertEquals(model, UserAutoSelectStore.read(owner).model)
    }

    @Test fun providerThatOnlyPointsAtLoopbackCannotAuthorizeCleanup() = runBlocking {
        val doc = document(0,0)
        val array = doc.getJSONArray("outbounds")
        for (i in 0 until array.length()) array.getJSONObject(i).getJSONObject("settings").put("address","127.0.0.1")
        val group = source(0)
        val receipt = importBody(group, JSONArray().put(doc).put(outbound("local","127.0.0.1")).toString())
        assertEquals(0, receipt.excluded)
        assertEquals(4L, HubDatabase.proxyDao.countByGroup(group.id))
    }

    @Test fun variableDocumentCountsStayIndependentAcrossEncodingChanges() = runBlocking {
        val storage = HubDatabase.groupDao.createGroup(ProxyGroup(ungrouped = true))
        val seen = mutableSetOf<Long>()
        for ((index, count) in listOf(3, 5, 1, 10).withIndex()) {
            val group = source(index)
            val docs = (0 until count).map { item ->
                val doc = document(index, 0).put("remarks", "Variant $item")
                val routing = doc.getJSONObject("routing")
                val tag = "pool-${item % 2}"
                for (field in listOf("rules", "balancers")) {
                    val entries = routing.getJSONArray(field)
                    while (entries.length() > 1) entries.remove(1)
                    entries.getJSONObject(0).put(if (field == "rules") "balancerTag" else "tag", tag)
                }
                doc
            }
            val raw = JSONArray(docs).toString()
            val encoded = Base64.getEncoder().encodeToString(raw.toByteArray())
            importBody(group, Base64.getEncoder().encodeToString(encoded.toByteArray()))
            val before = SubscriptionProjection.rows(group.id).associate { it.displayName() to it.id }
            assertEquals(count, before.size)
            assertTrue(before.values.all(seen::add))
            repeat(10) { round ->
                if (round == 5) restoreProviderBackup()
                val reordered = if (round % 2 == 0) docs.reversed() else docs
                importBody(group, JSONArray(reordered).toString())
                for (row in SubscriptionProjection.rows(group.id)) {
                    val view = com.niefigger.hub.fmt.internal.ProviderDefinition.read(row)
                    assertEquals(group.id, view.sourceId)
                    assertEquals(before.getValue(view.displayName), view.logicalId)
                    assertTrue(view.canRender)
                    assertTrue(view.plan.members.all { it.capabilities.tcp })
                }
            }
            val rows = SubscriptionProjection.rows(group.id)
            assertEquals(before, rows.associate { it.displayName() to it.id })
            for (row in rows) {
                val plan = AutoSelectValidator.validate(requireNotNull(row.autoSelectBean))
                assertTrue(plan.members.all { it.proxy.serverAddress.endsWith(".s$index.nf-fixture.net") })
            }
        }
        assertEquals(19, seen.size)
        assertTrue(SubscriptionProjection.rows(storage).isEmpty())
    }

    // Keep the production resolver and importer, replacing only the Android JNI log sink.
    @org.robolectric.annotation.Implements(com.niefigger.hub.util.logging.Logs::class, isInAndroidSdk = false)
    class LocalLog {
        @org.robolectric.annotation.Implementation fun i(message: String) = checkSafe(message)
        @org.robolectric.annotation.Implementation fun d(message: String) = checkSafe(message)
        @org.robolectric.annotation.Implementation fun w(message: String) = checkSafe(message)
        private fun checkSafe(message: String) {
            assertFalse(message.contains("fixture.invalid") || message.contains("nf-fixture.net"))
        }
    }

    @Config(shadows = [LocalLog::class], instrumentedPackages = ["com.niefigger.hub.util.logging"])
    @Test fun reviewedContentImportIsAtomic() = runBlocking {
        val doc = document(1, 0)
        doc.getJSONObject("routing").getJSONArray("balancers").getJSONObject(1)
            .getJSONObject("strategy").put("type", "unsupported")
        val db = HubDatabase.instance
        val before = HubDatabase.groupDao.allGroups().size
        suspend fun applyReview(choice: Set<Int>) {
            val group = source(8)
            val sub = requireNotNull(group.subscription)
            sub.link = "content://fixture.invalid/review"
            org.robolectric.Shadows.shadowOf(NieFiggerHub.application.contentResolver).registerInputStream(
                android.net.Uri.parse(sub.link), doc.toString().byteInputStream())
            val loaded = SubscriptionAcquisition.loadForImport(group, sub, false) {
                assertEquals(2, it.compatible)
                assertEquals(1, it.incompatible)
                if (choice.isEmpty()) throw CancellationException()
                choice
            }
            val prepared = SubscriptionPreparation.prepare(loaded.proxies, group, sub) { _, _ -> error("DNS") }
            RawUpdater.persistNew(group, loaded, prepared, null, noCreate)
            assertEquals(2L, HubDatabase.proxyDao.countByGroup(group.id))
            assertTrue(runCatching { importBody(group, doc.toString()) }.isFailure)
            assertEquals(2L, HubDatabase.proxyDao.countByGroup(group.id))
        }
        try { applyReview(emptySet()); fail("cancelled review persisted") } catch (_: CancellationException) { }
        assertEquals(before, HubDatabase.groupDao.allGroups().size)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""CREATE TRIGGER deny_second BEFORE INSERT ON proxy_entities
            WHEN (SELECT COUNT(*) FROM proxy_entities) > 0 BEGIN SELECT RAISE(ABORT, 'test'); END""")
        try { assertTrue(runCatching { applyReview(setOf(0,2)) }.isFailure) }
        finally { sql.execSQL("DROP TRIGGER deny_second") }
        assertEquals(before, HubDatabase.groupDao.allGroups().size)
        applyReview(setOf(0,2))
        assertEquals(before + 1, HubDatabase.groupDao.allGroups().size)
    }
}

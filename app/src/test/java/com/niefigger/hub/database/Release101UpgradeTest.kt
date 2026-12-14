package com.niefigger.hub.database

import android.app.Application
import android.content.Context
import android.os.Parcel
import androidx.room.Room
import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.util.encoding.Base64Codec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class Release101UpgradeTest {
    private fun binary(write: (ByteBufferOutput) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        ByteBufferOutput(bytes).use(write)
        return bytes.toByteArray()
    }

    // SubscriptionBean v1, as emitted by the published 1.0.1 tag.
    private fun legacy(out: ByteBufferOutput) {
        out.writeInt(1); out.writeInt(0); out.writeString("https://source.invalid/list")
        out.writeBoolean(false); out.writeBoolean(true); out.writeBoolean(false)
        out.writeString("old-agent"); out.writeBoolean(false); out.writeInt(1440)
        out.writeInt(123); out.writeString("total=100")
    }

    private fun record(bytes: ByteArray): JSONArray {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeByteArray(bytes)
            JSONArray().put(Base64Codec.encodeUrlWithoutPadding(parcel.marshall()))
        } finally { parcel.recycle() }
    }

    @Test fun migrateRealSchemaAndReadLegacyBackup() {
        val context = RuntimeEnvironment.getApplication()
        val dbName = "upgrade-101.db"
        val schema = "schemas/com.niefigger.hub.database.HubDatabase/6.json"
        val file = listOf(File(schema), File("app", schema)).first { it.exists() }
        val entities = JSONObject(file.readText()).getJSONObject("database").getJSONArray("entities")
        val socks = SOCKSBean().apply {
            name = "Legacy"
            serverAddress = "edge.invalid"
            serverPort = 1080
            initializeDefaultValues()
        }
        val uuid = "00000000-0000-4000-8000-000000000007"
        context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null).use { db ->
            for (i in 0 until entities.length()) {
                val table = entities.getJSONObject(i)
                fun create(entry: JSONObject) = db.execSQL(entry.getString("createSql")
                    .replace("${'$'}{TABLE_NAME}", table.getString("tableName")))
                create(table)
                val indices = table.optJSONArray("indices") ?: JSONArray()
                for (j in 0 until indices.length()) create(indices.getJSONObject(j))
            }
            db.execSQL("""INSERT INTO proxy_groups(id,userOrder,ungrouped,name,type,subscription,`order`,
                isSelector,frontProxy,landingProxy) VALUES(9,1,0,'Legacy',?,?,0,1,0,0)""",
                arrayOf(GroupType.SUBSCRIPTION, binary(::legacy)))
            db.execSQL("""INSERT INTO proxy_entities(id,groupId,type,userOrder,tx,rx,status,ping,uuid,socksBean)
                VALUES(7,9,0,1,987,654,1,20,?,?)""", arrayOf(uuid, KryoConverters.serialize(socks)))
            db.execSQL("""INSERT INTO rules(id,name,config,userOrder,enabled,domains,ip,port,sourcePort,
                network,source,protocol,outbound,packages) VALUES(2,'rule','',1,1,'edge.invalid','','','','','','',7,'')""")
            db.version = 6
        }
        val current = Room.databaseBuilder(context, HubDatabase::class.java, dbName).allowMainThreadQueries().build()
        try {
            val row = requireNotNull(current.proxyDao().getById(7))
            val group = requireNotNull(current.groupDao().getById(9))
            assertEquals(10, current.openHelper.writableDatabase.version)
            assertEquals(uuid, row.uuid)
            assertEquals(987L, row.tx)
            assertEquals(654L, row.rx)
            assertEquals("edge.invalid", row.requireBean().serverAddress)
            assertNull(row.autoSelectBean)
            assertTrue(group.isSelector)
            assertEquals("old-agent", group.subscription!!.customUserAgent)
            assertFalse(group.subscription!!.sendDeviceId)
            assertEquals(7L, current.rulesDao().getById(2)!!.outbound)
            assertTrue(current.userAutoSelectDao().all().isEmpty())
            val legacyGroup = binary {
                it.writeInt(1); it.writeLong(9); it.writeLong(1); it.writeBoolean(false)
                it.writeString("Legacy"); it.writeInt(GroupType.SUBSCRIPTION); legacy(it)
                it.writeInt(0); it.writeBoolean(true); it.writeLong(0); it.writeLong(0)
            }
            val content = JSONObject().put("version", 1).put("groups", record(legacyGroup))
                .put("profiles", record(KryoConverters.serialize(row)))
            val plan = BackupImportPlan.decode(content, true, false, false)
            assertEquals(uuid, plan.profiles!!.single().uuid)
            assertEquals(987L, plan.profiles!!.single().tx)
            assertTrue(plan.groups!!.single().isSelector)
            assertEquals("old-agent", plan.groups!!.single().subscription!!.customUserAgent)
            current.runInTransaction {
                current.proxyDao().reset()
                current.groupDao().reset()
                current.groupDao().insert(plan.groups!!)
                current.proxyDao().insert(plan.profiles!!)
            }
            assertEquals(uuid, current.proxyDao().getById(7)!!.uuid)
            assertEquals("old-agent", current.groupDao().getById(9)!!.subscription!!.customUserAgent)
        } finally { current.close() }
    }
}

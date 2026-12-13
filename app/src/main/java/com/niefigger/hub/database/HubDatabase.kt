package com.niefigger.hub.database

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import dev.matrix.roomigrant.GenerateRoomMigrations
import com.niefigger.hub.Key
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.gson.GsonConverters
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

@Database(
    entities = [ProxyGroup::class, ProxyEntity::class, RuleEntity::class, UserAutoSelectRow::class],
    version = 10,
    autoMigrations = [
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10)
    ]
)
@TypeConverters(value = [KryoConverters::class, GsonConverters::class])
@GenerateRoomMigrations
abstract class HubDatabase : RoomDatabase() {

    companion object {
        @OptIn(DelicateCoroutinesApi::class)
        @Suppress("EXPERIMENTAL_API_USAGE")
        val instance by lazy {
            NieFiggerHub.application.getDatabasePath(Key.DB_PROFILE).parentFile?.mkdirs()
            Room.databaseBuilder(NieFiggerHub.application, HubDatabase::class.java, Key.DB_PROFILE)
//                .addMigrations(*HubDatabase_Migrations.build())
                .setJournalMode(JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .enableMultiInstanceInvalidation()
                // Never erase persisted user data when a migration path is unavailable.
                .setQueryExecutor { GlobalScope.launch { it.run() } }
                .build()
        }

        val groupDao by lazy { com.niefigger.hub.bg.root.RootBootInputs.groups(instance.groupDao()) }
        val proxyDao by lazy { com.niefigger.hub.bg.root.RootBootInputs.profiles(instance.proxyDao()) }
        val rulesDao by lazy { com.niefigger.hub.bg.root.RootBootInputs.rules(instance.rulesDao()) }

    }

    abstract fun groupDao(): ProxyGroup.Dao
    abstract fun proxyDao(): ProxyEntity.Dao
    abstract fun rulesDao(): RuleEntity.Dao
    internal abstract fun userAutoSelectDao(): UserAutoSelectDao

}

package com.niefigger.hub.database.preference

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.matrix.roomigrant.GenerateRoomMigrations
import com.niefigger.hub.Key
import com.niefigger.hub.SagerNet
import com.niefigger.hub.ktx.processCoroutineScope
import kotlinx.coroutines.launch

@Database(entities = [KeyValuePair::class], version = 1)
@GenerateRoomMigrations
abstract class PublicDatabase : RoomDatabase() {
    companion object {
        val instance by lazy {
            SagerNet.application.getDatabasePath(Key.DB_PROFILE).parentFile?.mkdirs()
            Room.databaseBuilder(SagerNet.application, PublicDatabase::class.java, Key.DB_PUBLIC)
                .setJournalMode(JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .enableMultiInstanceInvalidation()
                // Never erase persisted user data when a migration path is unavailable.
                .setQueryExecutor { processCoroutineScope.launch { it.run() } }
                .build()
        }

        val kvPairDao by lazy { com.niefigger.hub.bg.root.RootBootInputs.preferences(instance.keyValuePairDao()) }
    }

    abstract fun keyValuePairDao(): KeyValuePair.Dao

}

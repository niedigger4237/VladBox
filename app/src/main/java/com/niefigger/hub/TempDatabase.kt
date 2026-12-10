package com.niefigger.hub

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.preference.KeyValuePair
import com.niefigger.hub.util.coroutines.processCoroutineScope
import kotlinx.coroutines.launch

@Database(entities = [KeyValuePair::class], version = 1)
abstract class TempDatabase : RoomDatabase() {

    companion object {
        @Suppress("EXPERIMENTAL_API_USAGE")
        private val instance by lazy {
            Room.inMemoryDatabaseBuilder(NieFiggerHub.application, TempDatabase::class.java)
                .allowMainThreadQueries()
                .fallbackToDestructiveMigration()
                .setQueryExecutor { processCoroutineScope.launch { it.run() } }
                .build()
        }

        val profileCacheDao get() = instance.profileCacheDao()

    }

    abstract fun profileCacheDao(): KeyValuePair.Dao
}
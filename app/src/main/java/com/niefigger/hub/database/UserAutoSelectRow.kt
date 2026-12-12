package com.niefigger.hub.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/** Independent ID space. Never expose these IDs to service intents or ProxyEntity.Dao. */
@Entity(
    tableName = "user_auto_select",
    indices = [Index("uuid", unique = true), Index("sourceId"), Index("logicalId", unique = true)],
    foreignKeys = [ForeignKey(entity = ProxyGroup::class, parentColumns = ["id"],
        childColumns = ["sourceId"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(entity = ProxyEntity::class, parentColumns = ["id"],
            childColumns = ["logicalId"], onDelete = ForeignKey.CASCADE)]
)
internal data class UserAutoSelectRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val sourceId: Long?,
    val revision: Long,
    val definition: ByteArray,
    val tx: Long = 0,
    val rx: Long = 0,
    val logicalId: Long? = null,
)

@Dao
internal interface UserAutoSelectDao {
    @Query("SELECT * FROM user_auto_select ORDER BY id")
    fun all(): List<UserAutoSelectRow>

    @Query("UPDATE user_auto_select SET sourceId = :source WHERE uuid = :uuid AND sourceId IS NULL AND revision = :revision")
    fun undoDetach(uuid: String, revision: Long, source: Long): Int

    @Query("UPDATE proxy_entities SET rx = rx + :rx, tx = tx + :tx WHERE id = :id AND uuid = :uuid AND type = :type " +
        "AND EXISTS (SELECT 1 FROM user_auto_select WHERE logicalId = :id AND uuid = :uuid)")
    fun credit(id: Long, uuid: String, type: Int, rx: Long, tx: Long): Int

    @Insert fun insert(row: UserAutoSelectRow): Long

    @Query("UPDATE user_auto_select SET logicalId = :id, tx = 0, rx = 0 WHERE uuid = :uuid AND logicalId IS NULL")
    fun attach(uuid: String, id: Long): Int

    @Query("SELECT * FROM user_auto_select WHERE uuid = :uuid")
    fun find(uuid: String): UserAutoSelectRow?

    @Query("SELECT uuid FROM user_auto_select WHERE sourceId = :source")
    fun subscribers(source: Long): List<String>

    @Query("UPDATE user_auto_select SET definition = :bytes, revision = revision + 1 WHERE uuid = :uuid AND revision = :revision AND sourceId = :source")
    fun replace(uuid: String, source: Long, revision: Long, bytes: ByteArray): Int

    @Query("UPDATE proxy_entities SET uuid = :uuid WHERE id = :id AND groupId = :source AND uuid = ''")
    fun identify(source: Long, id: Long, uuid: String): Int
}

package com.defense.antibomber.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions")
interface FilterLogDao {
    @Insert
    fun insert(entity: FilterLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIgnore(entity: FilterLogEntity): Long

    @Query(
        """
        DELETE FROM filter_log
        WHERE id NOT IN (
            SELECT id FROM filter_log
            ORDER BY received_at DESC, id DESC
            LIMIT :maxEntries
        )
        """,
    )
    fun trimToMaxEntries(maxEntries: Int)

    @Transaction
    fun insertAndTrim(entity: FilterLogEntity, maxEntries: Int): Long {
        val insertedId = insert(entity)
        trimToMaxEntries(maxEntries)
        return insertedId
    }

    @Query("SELECT * FROM filter_log ORDER BY received_at DESC, id DESC")
    fun observeAll(): Flow<List<FilterLogEntity>>

    @Query("SELECT * FROM filter_log WHERE entry_uuid = :entryUuid LIMIT 1")
    fun getByUuid(entryUuid: String): FilterLogEntity?

    @Query("SELECT * FROM filter_log WHERE id = :id LIMIT 1")
    fun getById(id: Long): FilterLogEntity?

    @Query("SELECT restored_sms_id FROM filter_log WHERE restored_sms_id IS NOT NULL AND restored_sms_id > 0")
    fun getAllRestoredSmsIds(): List<Long>

    @Query("UPDATE filter_log SET restore_after_sms_id = :afterSmsId WHERE entry_uuid = :entryUuid")
    fun setRestoreAfterSmsId(entryUuid: String, afterSmsId: Long)

    @Query(
        """
        UPDATE filter_log
        SET is_restored = 1, restored_sms_id = :restoredSmsId, restore_after_sms_id = NULL
        WHERE entry_uuid = :entryUuid
        """,
    )
    fun markRestored(entryUuid: String, restoredSmsId: Long)

    @Query("DELETE FROM filter_log WHERE id = :id")
    fun deleteById(id: Long): Int

    @Query("DELETE FROM filter_log")
    fun clearAll()

    @Query("SELECT COUNT(*) FROM filter_log")
    fun countAll(): Int
}

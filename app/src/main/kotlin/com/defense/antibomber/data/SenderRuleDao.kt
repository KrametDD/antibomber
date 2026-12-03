package com.defense.antibomber.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SenderRuleDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIgnore(rule: SenderRuleEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertAllIgnore(rules: List<SenderRuleEntity>): List<Long>

    @Query("SELECT * FROM sender_rules WHERE list_type = :listType ORDER BY created_at DESC, id DESC")
    fun observeByType(listType: SenderListType): Flow<List<SenderRuleEntity>>

    @Query("SELECT list_type, COUNT(*) AS count FROM sender_rules GROUP BY list_type")
    fun observeCounts(): Flow<List<SenderListTypeCount>>

    @Query("SELECT normalized_key FROM sender_rules WHERE list_type = :listType")
    fun getKeysByType(listType: SenderListType): List<String>

    @Query("SELECT * FROM sender_rules WHERE list_type = :listType ORDER BY created_at DESC, id DESC")
    fun getAllByType(listType: SenderListType): List<SenderRuleEntity>

    @Query("SELECT * FROM sender_rules WHERE id = :id LIMIT 1")
    fun getById(id: Long): SenderRuleEntity?

    @Query(
        """
        SELECT * FROM sender_rules
        WHERE list_type = :listType AND normalized_key = :normalizedKey
        LIMIT 1
        """,
    )
    fun findByTypeAndKey(listType: SenderListType, normalizedKey: String): SenderRuleEntity?

    @Update
    fun update(rule: SenderRuleEntity): Int

    @Query("DELETE FROM sender_rules WHERE id = :id")
    fun deleteById(id: Long): Int
}

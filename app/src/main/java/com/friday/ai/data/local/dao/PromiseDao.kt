package com.friday.ai.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.friday.ai.data.local.entity.PromiseEntity

@Dao
interface PromiseDao {

    @Insert
    suspend fun insert(promise: PromiseEntity): Long

    /** Those with a time first, the soonest first; then the rest, newest first. */
    @Query("SELECT * FROM promises WHERE done = 0 ORDER BY dueAt IS NULL, dueAt ASC, createdAt DESC")
    suspend fun open(): List<PromiseEntity>

    @Query("UPDATE promises SET done = 1 WHERE id = :id")
    suspend fun markDone(id: Long)

    @Query("UPDATE promises SET remindedAt = :at WHERE id = :id")
    suspend fun markReminded(id: Long, at: Long)

    @Query("DELETE FROM promises WHERE id = :id")
    suspend fun delete(id: Long)
}

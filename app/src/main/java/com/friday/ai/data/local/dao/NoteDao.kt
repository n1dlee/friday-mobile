package com.friday.ai.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.friday.ai.data.local.entity.NoteEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteDao {

    @Insert
    suspend fun insert(note: NoteEntity): Long

    /** Newest first. */
    @Query("SELECT * FROM notes ORDER BY createdAt DESC, id DESC")
    suspend fun all(): List<NoteEntity>

    @Query("SELECT * FROM notes ORDER BY createdAt DESC, id DESC")
    fun observe(): Flow<List<NoteEntity>>

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: Long)
}

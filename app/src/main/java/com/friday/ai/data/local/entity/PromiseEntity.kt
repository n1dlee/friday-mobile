package com.friday.ai.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/** Something the owner said they would do, and for whom; see [com.friday.ai.core.memory.Promises]. */
@Serializable
@Entity(tableName = "promises")
data class PromiseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val who: String?,
    val what: String,
    /** Epoch millis it should be done by; null when no time was named. */
    val dueAt: Long?,
    val createdAt: Long = System.currentTimeMillis(),
    val done: Boolean = false,
    /** When the owner was last reminded of it. */
    val remindedAt: Long = 0
)

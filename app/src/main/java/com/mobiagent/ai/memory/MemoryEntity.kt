package com.mobiagent.ai.memory

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String,        // preference, fact, task, project, qa, context
    val content: String,         // ciphertext when encrypted == true
    val sensitivity: String,     // low, medium, high
    val source: String,          // chat, screen, manual, system
    val confidence: Float,
    val createdAt: Long,
    val updatedAt: Long,
    val retentionDays: Int,
    val pinned: Boolean = false,
    val localOnly: Boolean = true,
    @ColumnInfo(defaultValue = "0") val encrypted: Boolean = false
)

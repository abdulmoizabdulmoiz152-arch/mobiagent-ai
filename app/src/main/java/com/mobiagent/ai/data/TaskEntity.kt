package com.mobiagent.ai.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val command: String,
    val status: String,
    val createdAt: Long = System.currentTimeMillis()
)
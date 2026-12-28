package com.mobiagent.ai.tasks

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goal: String,
    val status: String, // queued, running, blocked, completed, failed, cancelled
    val priority: Int = 0,
    val checkpoint: String = "",
    val lastUpdate: Long = System.currentTimeMillis(),
    val errorMessage: String = ""
)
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
    val errorMessage: String = "",
    val attempts: Int = 0,
    val maxAttempts: Int = 3,
    val dedupeKey: String = "",
    val resultSummary: String = "",
    val nextRunAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val STATUS_QUEUED = "queued"
        const val STATUS_RUNNING = "running"
        const val STATUS_BLOCKED = "blocked"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
        const val STATUS_CANCELLED = "cancelled"
    }
}

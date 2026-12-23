package com.mobiagent.ai.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class TaskStatus { RUNNING, AWAITING_APPROVAL, SUCCEEDED, FAILED, CANCELED, PARTIAL }

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val command: String,
    val summary: String = "",
    val status: String = TaskStatus.RUNNING.name,
    val riskLevel: String = "R0_READ_ONLY",
    val providerId: String = "gemini",
    val modelId: String = "",
    val outcome: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

@Entity(tableName = "task_steps", indices = [Index("taskId")])
data class TaskStepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val stepOrder: Int,
    val stepId: String,
    val toolId: String,
    val argumentsSummary: String,
    val userVisibleReason: String = "",
    val state: String = "PENDING",
    val resultSummary: String = "",
    val verification: String = "",
    val errorCode: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "approval_records", indices = [Index("taskId")])
data class ApprovalRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val stepId: String,
    val toolId: String,
    val payloadHash: String,
    val decision: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_notes")
data class LocalNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val body: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

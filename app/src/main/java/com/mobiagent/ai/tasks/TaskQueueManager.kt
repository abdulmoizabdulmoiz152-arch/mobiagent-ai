package com.mobiagent.ai.tasks

import android.content.Context
import androidx.room.Room

class TaskQueueManager(context: Context) {
    private val db = Room.databaseBuilder(context, TaskDatabase::class.java, "mobiagent_tasks.db").build()
    private val dao = db.taskDao()

    suspend fun enqueue(goal: String, priority: Int = 0): Long =
        dao.insert(TaskEntity(goal = goal, status = "queued", priority = priority))

    suspend fun running(): List<TaskEntity> = dao.byStatus("running")
    suspend fun queued(): List<TaskEntity> = dao.byStatus("queued")
    suspend fun all(): List<TaskEntity> = dao.all()

    suspend fun markRunning(id: Long) {
        dao.all().firstOrNull { it.id == id }?.let { dao.update(it.copy(status = "running", lastUpdate = System.currentTimeMillis())) }
    }

    suspend fun markCompleted(id: Long) {
        dao.all().firstOrNull { it.id == id }?.let { dao.update(it.copy(status = "completed", lastUpdate = System.currentTimeMillis())) }
    }

    suspend fun markFailed(id: Long, error: String) {
        dao.all().firstOrNull { it.id == id }?.let { dao.update(it.copy(status = "failed", errorMessage = error, lastUpdate = System.currentTimeMillis())) }
    }

    suspend fun recoverInterrupted() {
        dao.byStatus("running").forEach { dao.update(it.copy(status = "queued", lastUpdate = System.currentTimeMillis())) }
    }
}
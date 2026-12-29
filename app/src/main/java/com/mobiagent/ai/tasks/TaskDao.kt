package com.mobiagent.ai.tasks

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(t: TaskEntity): Long

    @Update
    suspend fun update(t: TaskEntity)

    @Query("SELECT * FROM tasks ORDER BY priority DESC, createdAt ASC")
    suspend fun all(): List<TaskEntity>

    @Query("SELECT * FROM tasks ORDER BY priority DESC, createdAt ASC")
    fun observeAll(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE status = :status ORDER BY priority DESC, createdAt ASC")
    suspend fun byStatus(status: String): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun byId(id: Long): TaskEntity?

    @Query("SELECT * FROM tasks WHERE dedupeKey = :key AND status IN ('queued', 'running', 'blocked') ORDER BY id ASC LIMIT 1")
    suspend fun findActiveByDedupe(key: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE status = 'queued' AND nextRunAt <= :now ORDER BY priority DESC, createdAt ASC")
    suspend fun dueQueued(now: Long): List<TaskEntity>

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM tasks")
    suspend fun clearAll()
}

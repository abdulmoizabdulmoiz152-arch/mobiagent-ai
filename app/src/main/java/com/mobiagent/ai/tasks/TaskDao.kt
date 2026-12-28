package com.mobiagent.ai.tasks

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface TaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(t: TaskEntity): Long
    @Update suspend fun update(t: TaskEntity)
    @Query("SELECT * FROM tasks ORDER BY priority DESC, lastUpdate DESC") suspend fun all(): List<TaskEntity>
    @Query("SELECT * FROM tasks WHERE status = :status") suspend fun byStatus(status: String): List<TaskEntity>
    @Query("DELETE FROM tasks WHERE id = :id") suspend fun delete(id: Long)
}
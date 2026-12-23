package com.mobiagent.ai.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface TaskDao {
    @Insert
    suspend fun insert(task: TaskEntity): Long

    @Query("SELECT * FROM tasks ORDER BY createdAt DESC LIMIT 50")
    suspend fun recent(): List<TaskEntity>
}
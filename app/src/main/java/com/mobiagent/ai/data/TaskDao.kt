package com.mobiagent.ai.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Insert
    suspend fun insert(task: TaskEntity): Long

    @Update
    suspend fun update(task: TaskEntity)

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun getById(id: Long): TaskEntity?

    @Query("SELECT * FROM tasks ORDER BY createdAt DESC, id DESC LIMIT 100")
    fun observeRecent(): Flow<List<TaskEntity>>

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM tasks")
    suspend fun deleteAll()
}

@Dao
interface TaskStepDao {
    @Insert
    suspend fun insert(step: TaskStepEntity): Long

    @Update
    suspend fun update(step: TaskStepEntity)

    @Query("SELECT * FROM task_steps WHERE taskId = :taskId ORDER BY stepOrder ASC")
    fun observeForTask(taskId: Long): Flow<List<TaskStepEntity>>

    @Query("SELECT * FROM task_steps WHERE taskId = :taskId ORDER BY stepOrder ASC")
    suspend fun getForTask(taskId: Long): List<TaskStepEntity>

    @Query("DELETE FROM task_steps WHERE taskId = :taskId")
    suspend fun deleteForTask(taskId: Long)

    @Query("DELETE FROM task_steps")
    suspend fun deleteAll()
}

@Dao
interface ApprovalDao {
    @Insert
    suspend fun insert(record: ApprovalRecordEntity): Long

    @Query("SELECT * FROM approval_records WHERE taskId = :taskId ORDER BY createdAt ASC")
    suspend fun getForTask(taskId: Long): List<ApprovalRecordEntity>

    @Query("DELETE FROM approval_records WHERE taskId = :taskId")
    suspend fun deleteForTask(taskId: Long)

    @Query("DELETE FROM approval_records")
    suspend fun deleteAll()
}

@Dao
interface LocalNoteDao {
    @Insert
    suspend fun insert(note: LocalNoteEntity): Long

    @Query("SELECT * FROM local_notes WHERE id = :id")
    suspend fun getById(id: Long): LocalNoteEntity?

    @Query("SELECT * FROM local_notes ORDER BY createdAt DESC, id DESC LIMIT 100")
    fun observeRecent(): Flow<List<LocalNoteEntity>>

    @Query("DELETE FROM local_notes WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM local_notes")
    suspend fun deleteAll()
}

package com.mobiagent.ai.project

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface ProjectFileDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(file: ProjectFile): Long

    @Query("SELECT * FROM project_files ORDER BY path ASC")
    suspend fun all(): List<ProjectFile>

    @Query("SELECT * FROM project_files WHERE path = :path")
    suspend fun findByPath(path: String): ProjectFile?

    @Query("DELETE FROM project_files WHERE path = :path")
    suspend fun deleteByPath(path: String)

    @Query("DELETE FROM project_files")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM project_files")
    suspend fun count(): Int
}
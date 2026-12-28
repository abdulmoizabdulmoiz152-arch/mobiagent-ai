package com.mobiagent.ai.project

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "project_files")
data class ProjectFile(
    @PrimaryKey val path: String,
    val content: String,
    val updatedAt: Long = System.currentTimeMillis()
)
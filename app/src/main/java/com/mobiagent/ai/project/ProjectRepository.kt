package com.mobiagent.ai.project

import android.content.Context
import androidx.room.Room

class ProjectRepository(context: Context) {
    private val db = Room.databaseBuilder(context, ProjectDatabase::class.java, "mobiagent_projects.db").build()
    private val dao = db.projectFileDao()

    suspend fun saveFile(path: String, content: String): Long =
        dao.insert(ProjectFile(path = path, content = content))

    suspend fun getFile(path: String): ProjectFile? = dao.findByPath(path)

    suspend fun listFiles(): List<ProjectFile> = dao.all()

    suspend fun deleteFile(path: String) = dao.deleteByPath(path)

    suspend fun clearAll() = dao.clearAll()

    suspend fun count(): Int = dao.count()
}
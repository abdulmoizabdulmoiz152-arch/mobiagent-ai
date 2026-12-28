package com.mobiagent.ai.research

import android.content.Context
import androidx.room.Room

class ResearchRepository(context: Context) {
    private val db = Room.databaseBuilder(context, com.mobiagent.ai.memory.MemoryDatabase::class.java, "mobiagent_memory.db").build()
    private val dao = db.researchDao()

    suspend fun save(query: String, result: ResearchResult): Long =
        dao.insert(ResearchEntity(query = query, title = result.title, url = result.url, snippet = result.snippet, source = result.source))

    suspend fun recent(): List<ResearchEntity> = dao.recent()

    suspend fun clearAll() = dao.clearAll()
}
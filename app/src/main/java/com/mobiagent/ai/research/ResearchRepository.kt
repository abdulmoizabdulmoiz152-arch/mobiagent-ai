package com.mobiagent.ai.research

import android.content.Context
import com.mobiagent.ai.memory.MemoryDatabase

class ResearchRepository(context: Context) {
    private val db = MemoryDatabase.get(context.applicationContext)
    private val dao = db.researchDao()

    suspend fun save(query: String, result: ResearchResult): Long =
        dao.insert(ResearchEntity(query = query, title = result.title, url = result.url, snippet = result.snippet, source = result.source))

    suspend fun saveAll(query: String, results: List<ResearchResult>): Int {
        var saved = 0
        for (result in results) {
            runCatching { save(query, result) }.onSuccess { saved++ }
        }
        return saved
    }

    suspend fun recent(): List<ResearchEntity> = dao.recent()

    suspend fun clearAll() = dao.clearAll()
}

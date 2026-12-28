package com.mobiagent.ai.memory

import android.content.Context
import androidx.room.Room

class MemoryRepository(context: Context) {
    private val db = Room.databaseBuilder(context, MemoryDatabase::class.java, "mobiagent_memory.db").build()
    private val dao = db.memoryDao()

    suspend fun save(category: String, content: String, sensitivity: String = "low", source: String = "chat", confidence: Float = 0.8f) {
        val now = System.currentTimeMillis()
        dao.insert(MemoryEntity(
            category = category, content = content, sensitivity = sensitivity,
            source = source, confidence = confidence, createdAt = now, updatedAt = now,
            retentionDays = 365, localOnly = true
        ))
    }

    suspend fun search(q: String): List<MemoryEntity> = dao.search(q)

    suspend fun all(): List<MemoryEntity> = dao.all()

    suspend fun contextFor(query: String, limit: Int = 8): String {
        val hits = dao.search(query).take(limit)
        if (hits.isEmpty()) return ""
        return "Relevant memory:\n" + hits.joinToString("\n") { "- [${it.category}] ${it.content}" }
    }

    suspend fun deleteAll() = dao.clearAll()
}
package com.mobiagent.ai.research

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "research_history")
data class ResearchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val query: String,
    val title: String,
    val url: String,
    val snippet: String,
    val source: String,
    val createdAt: Long = System.currentTimeMillis()
)
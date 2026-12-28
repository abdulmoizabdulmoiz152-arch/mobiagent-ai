package com.mobiagent.ai.memory

import androidx.room.Database
import androidx.room.RoomDatabase
import com.mobiagent.ai.research.ResearchDao
import com.mobiagent.ai.research.ResearchEntity

@Database(entities = [MemoryEntity::class, ResearchEntity::class], version = 2, exportSchema = false)
abstract class MemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun researchDao(): ResearchDao
}
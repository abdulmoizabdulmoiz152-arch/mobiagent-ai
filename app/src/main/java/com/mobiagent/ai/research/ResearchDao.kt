package com.mobiagent.ai.research

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface ResearchDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ResearchEntity): Long

    @Query("SELECT * FROM research_history ORDER BY createdAt DESC LIMIT 50")
    suspend fun recent(): List<ResearchEntity>

    @Query("DELETE FROM research_history")
    suspend fun clearAll()
}
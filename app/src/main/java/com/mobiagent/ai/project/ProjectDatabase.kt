package com.mobiagent.ai.project

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [ProjectFile::class], version = 1, exportSchema = false)
abstract class ProjectDatabase : RoomDatabase() {
    abstract fun projectFileDao(): ProjectFileDao
}
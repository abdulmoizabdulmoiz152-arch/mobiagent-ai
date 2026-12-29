package com.mobiagent.ai.memory

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mobiagent.ai.research.ResearchDao
import com.mobiagent.ai.research.ResearchEntity

@Database(entities = [MemoryEntity::class, ResearchEntity::class], version = 3, exportSchema = false)
abstract class MemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun researchDao(): ResearchDao

    companion object {
        /** Adds the research_history table when upgrading a V1 memory database. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `research_history` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`query` TEXT NOT NULL, `title` TEXT NOT NULL, `url` TEXT NOT NULL, " +
                        "`snippet` TEXT NOT NULL, `source` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
            }
        }

        /** Adds the encryption marker while preserving every existing memory row. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `encrypted` INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var instance: MemoryDatabase? = null

        fun get(context: Context): MemoryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MemoryDatabase::class.java,
                    "mobiagent_memory.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
    }
}

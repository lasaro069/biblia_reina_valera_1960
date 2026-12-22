package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UserNote::class,
        VoiceNote::class,
        SavedQuote::class,
        UserAccount::class,
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bibleDao(): BibleDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_accounts` (
                        `email` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `authProvider` TEXT NOT NULL,
                        `passwordHash` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `lastLoginAt` INTEGER NOT NULL,
                        PRIMARY KEY(`email`)
                    )
                    """.trimIndent()
                )
                db.execSQL("ALTER TABLE `user_notes` ADD COLUMN `ownerEmail` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `voice_notes` ADD COLUMN `ownerEmail` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `saved_quotes` ADD COLUMN `ownerEmail` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `voice_notes` ADD COLUMN `audioSha256` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "reina_valera_database"
                )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}

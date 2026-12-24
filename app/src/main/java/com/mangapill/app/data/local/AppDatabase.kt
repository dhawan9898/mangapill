package com.mangapill.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        MangaEntity::class,
        ChapterEntity::class,
        ReadingHistoryEntity::class,
        BookmarkEntity::class,
        ChapterProgressEntity::class,
        ReadMarkEntity::class,
        SeriesUpdateEntity::class
    ],
    version = 3,
    // Schemas are written to app/schemas (committed): a table change must come with a Migration
    // written against them, or everyone's library and history is wiped by the fallback below.
    exportSchema = true
)
@TypeConverters(DatabaseConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun mangaDao(): MangaDao
    abstract fun historyDao(): HistoryDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun updatesDao(): UpdatesDao

    companion object {
        /**
         * One step per version change, in order (1 -> 2, 2 -> 3, ...). Without the step for a new
         * version the app cannot open its database after the update; MigrationCoverageTest fails
         * the build before that can ship.
         */
        val MIGRATIONS: Array<androidx.room.migration.Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                // Another thread may have opened it while this one waited for the lock.
                INSTANCE?.let { return it }
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "mangapill_db"
                )
                    .addMigrations(*MIGRATIONS)
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}

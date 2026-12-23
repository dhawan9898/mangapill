package com.mangapill.app.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Progress per chapter. Before this, a series had one saved place and every chapter below it counted
 * as read; the read mark keeps exactly that for the series already in the history.
 */
internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `chapter_progress` (`mangaId` TEXT NOT NULL, `chapterId` TEXT NOT NULL, " +
                "`chapterNumber` REAL NOT NULL, `lastReadPage` INTEGER NOT NULL, `scrollPercentage` REAL NOT NULL, " +
                "`finished` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, PRIMARY KEY(`mangaId`, `chapterId`))"
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS `read_marks` (`mangaId` TEXT NOT NULL, `readBelow` REAL NOT NULL, PRIMARY KEY(`mangaId`))")
        db.execSQL(
            "INSERT INTO chapter_progress (mangaId, chapterId, chapterNumber, lastReadPage, scrollPercentage, finished, lastReadAt) " +
                "SELECT mangaId, chapterId, chapterNumber, lastReadPage, scrollPercentage, scrollPercentage >= 100, lastReadAt FROM reading_history"
        )
        db.execSQL("INSERT INTO read_marks (mangaId, readBelow) SELECT mangaId, chapterNumber FROM reading_history")
    }
}

/** Library categories can be changed (and synced), and new chapters of followed series are remembered. */
internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `bookmarks` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `series_updates` (`mangaId` TEXT NOT NULL, `latest` REAL NOT NULL, " +
                "`newCount` INTEGER NOT NULL, `foundAt` INTEGER NOT NULL, `checkedAt` INTEGER NOT NULL, PRIMARY KEY(`mangaId`))"
        )
    }
}

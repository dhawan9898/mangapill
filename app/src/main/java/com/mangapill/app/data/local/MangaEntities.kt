package com.mangapill.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.mangapill.app.data.model.BookmarkStatus
import com.mangapill.app.data.model.MangaStatus

@Entity(tableName = "mangas")
data class MangaEntity(
    @PrimaryKey val id: String,
    val title: String,
    val slug: String,
    val coverImage: String,
    val synopsis: String,
    val status: String,
    val rating: Float,
    val genresCsv: String,
    val sourceId: String,
    val latestChapterNumber: Float,
    val cachedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "chapters")
data class ChapterEntity(
    @PrimaryKey val id: String,
    val mangaId: String,
    val chapterNumber: Float,
    val title: String?,
    val releaseDate: String?,
    val url: String
)

/** Where a series is resumed: one row per series. What was read of each chapter is in [ChapterProgressEntity]. */
@Entity(tableName = "reading_history")
data class ReadingHistoryEntity(
    @PrimaryKey val mangaId: String,
    val chapterId: String,
    val chapterNumber: Float,
    val lastReadPage: Int,
    val scrollPercentage: Float,
    val lastReadAt: Long
)

/** How far one chapter was read. [finished] stays true when the chapter is opened again. */
@Entity(tableName = "chapter_progress", primaryKeys = ["mangaId", "chapterId"])
data class ChapterProgressEntity(
    val mangaId: String,
    val chapterId: String,
    val chapterNumber: Float,
    val lastReadPage: Int,
    val scrollPercentage: Float,
    val finished: Boolean,
    val lastReadAt: Long
)

/**
 * Every chapter numbered below [readBelow] counts as read. Written once for a series whose earlier
 * chapters were read before progress was kept per chapter, so their ticks survive the update.
 */
@Entity(tableName = "read_marks")
data class ReadMarkEntity(
    @PrimaryKey val mangaId: String,
    val readBelow: Float
)

@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey val mangaId: String,
    val status: String,
    val addedAt: Long,
    /** When the category was last changed; 0 for one never changed. The newest change wins a sync. */
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = 0
)

/**
 * The newest chapter seen of a followed series, and how many came out since the reader was told.
 * Kept on this device only: every device checks for itself.
 */
@Entity(tableName = "series_updates")
data class SeriesUpdateEntity(
    @PrimaryKey val mangaId: String,
    val latest: Float,
    val newCount: Int,
    val foundAt: Long,
    val checkedAt: Long
)

/** A saved title with its category. */
data class SavedRow(
    @Embedded val manga: MangaEntity,
    val category: String
)

/** A followed series with chapters not read yet, and how far it was read. */
data class SeriesUpdateRow(
    @Embedded val manga: MangaEntity,
    val latest: Float,
    val newCount: Int,
    val foundAt: Long,
    val readUpTo: Float
)

/** A reading-history row joined with the manga it belongs to. */
data class HistoryRow(
    @Embedded val manga: MangaEntity,
    val chapterId: String,
    val chapterNumber: Float,
    val lastReadPage: Int,
    val scrollPercentage: Float,
    val lastReadAt: Long
)

/** The highest chapter number opened in a series. */
data class FurthestChapter(val mangaId: String, val chapterNumber: Float)

class DatabaseConverters {
    @TypeConverter
    fun fromGenresList(genres: List<String>?): String {
        return genres?.joinToString(",") ?: ""
    }

    @TypeConverter
    fun toGenresList(data: String?): List<String> {
        if (data.isNullOrEmpty()) return emptyList()
        return data.split(",")
    }
}

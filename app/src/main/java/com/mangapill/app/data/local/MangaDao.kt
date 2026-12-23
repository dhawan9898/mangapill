package com.mangapill.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface MangaDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertManga(manga: MangaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMangas(mangas: List<MangaEntity>)

    @Query("SELECT * FROM mangas WHERE id = :mangaId")
    suspend fun getMangaById(mangaId: String): MangaEntity?

    @Query("SELECT * FROM mangas WHERE title LIKE '%' || :query || '%'")
    suspend fun searchMangas(query: String): List<MangaEntity>

    /** At most 999 ids per call (SQLite's limit on query arguments). */
    @Query("SELECT * FROM mangas WHERE id IN (:ids)")
    suspend fun getMangasByIds(ids: List<String>): List<MangaEntity>

    /** Every title remembered on the device (old unused ones are cleared, see removeOldTitles). */
    @Query("SELECT * FROM mangas")
    suspend fun getAllMangas(): List<MangaEntity>

    /** Titles last seen before [before] that are neither in history nor in My List. */
    @Query("SELECT * FROM mangas WHERE cachedAt < :before AND $UNUSED")
    suspend fun getUnusedMangas(before: Long): List<MangaEntity>

    @Query("DELETE FROM mangas WHERE id IN (:ids) AND cachedAt < :before AND $UNUSED")
    suspend fun deleteUnusedMangas(ids: List<String>, before: Long)

    companion object {
        const val UNUSED = "id NOT IN (SELECT mangaId FROM reading_history) AND id NOT IN (SELECT mangaId FROM bookmarks)"
    }
}

@Dao
interface HistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistory(history: ReadingHistoryEntity)

    @Query("SELECT * FROM reading_history WHERE mangaId = :mangaId")
    fun getHistoryForManga(mangaId: String): Flow<ReadingHistoryEntity?>

    @Query("SELECT * FROM reading_history WHERE mangaId = :mangaId")
    suspend fun getHistoryOnce(mangaId: String): ReadingHistoryEntity?

    @Query(
        "SELECT m.*, h.chapterId AS chapterId, h.chapterNumber AS chapterNumber, " +
            "h.lastReadPage AS lastReadPage, h.scrollPercentage AS scrollPercentage, h.lastReadAt AS lastReadAt " +
            "FROM reading_history h INNER JOIN mangas m ON m.id = h.mangaId ORDER BY h.lastReadAt DESC"
    )
    fun getHistoryRows(): Flow<List<HistoryRow>>

    @Query("SELECT * FROM reading_history")
    suspend fun getAllHistory(): List<ReadingHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistories(history: List<ReadingHistoryEntity>)

    /** Forgets all reading progress, per chapter included. */
    @Transaction
    suspend fun clearHistory() {
        clearPlaces()
        clearChapterProgress()
        clearReadMarks()
    }

    /** Forgets one series' reading progress, per chapter included. */
    @Transaction
    suspend fun deleteHistory(mangaId: String) {
        deletePlace(mangaId)
        deleteChapterProgress(mangaId)
        deleteReadMark(mangaId)
    }

    @Query("DELETE FROM reading_history")
    suspend fun clearPlaces()

    @Query("DELETE FROM chapter_progress")
    suspend fun clearChapterProgress()

    @Query("DELETE FROM read_marks")
    suspend fun clearReadMarks()

    @Query("DELETE FROM reading_history WHERE mangaId = :mangaId")
    suspend fun deletePlace(mangaId: String)

    @Query("DELETE FROM chapter_progress WHERE mangaId = :mangaId")
    suspend fun deleteChapterProgress(mangaId: String)

    @Query("DELETE FROM chapter_progress WHERE mangaId = :mangaId AND chapterId = :chapterId")
    suspend fun deleteOneChapter(mangaId: String, chapterId: String)

    @Query("DELETE FROM read_marks WHERE mangaId = :mangaId")
    suspend fun deleteReadMark(mangaId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChapterProgress(progress: ChapterProgressEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReadMark(mark: ReadMarkEntity)

    @Query("SELECT * FROM chapter_progress")
    suspend fun getAllChapterProgress(): List<ChapterProgressEntity>

    @Query("SELECT * FROM read_marks")
    suspend fun getAllReadMarks(): List<ReadMarkEntity>

    @Query("SELECT * FROM chapter_progress WHERE mangaId = :mangaId")
    fun getChapterProgress(mangaId: String): Flow<List<ChapterProgressEntity>>

    @Query("SELECT * FROM chapter_progress WHERE mangaId = :mangaId AND chapterId = :chapterId")
    suspend fun getChapterProgressOnce(mangaId: String, chapterId: String): ChapterProgressEntity?

    @Query("SELECT COUNT(*) FROM chapter_progress WHERE mangaId = :mangaId")
    suspend fun countChapterProgress(mangaId: String): Int

    @Query("SELECT * FROM read_marks WHERE mangaId = :mangaId")
    fun getReadMark(mangaId: String): Flow<ReadMarkEntity?>

    @Query("SELECT * FROM read_marks WHERE mangaId = :mangaId")
    suspend fun getReadMarkOnce(mangaId: String): ReadMarkEntity?

    @Query("DELETE FROM chapter_progress WHERE mangaId = :mangaId AND chapterId IN (:chapterIds)")
    suspend fun deleteChapterRows(mangaId: String, chapterIds: List<String>)

    @Query("SELECT * FROM chapter_progress WHERE mangaId = :mangaId")
    suspend fun getChapterRows(mangaId: String): List<ChapterProgressEntity>

    /** The furthest chapter opened in each series. */
    @Query("SELECT mangaId, MAX(chapterNumber) AS chapterNumber FROM chapter_progress GROUP BY mangaId")
    suspend fun getFurthestChapters(): List<FurthestChapter>
}

@Dao
interface BookmarkDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookmark(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE mangaId = :mangaId")
    suspend fun deleteBookmark(mangaId: String)

    @Query("SELECT * FROM bookmarks WHERE mangaId = :mangaId")
    fun getBookmark(mangaId: String): Flow<BookmarkEntity?>

    @Query("SELECT * FROM bookmarks WHERE mangaId = :mangaId")
    suspend fun getBookmarkOnce(mangaId: String): BookmarkEntity?

    @Query("SELECT m.* FROM mangas m INNER JOIN bookmarks b ON m.id = b.mangaId ORDER BY b.addedAt DESC")
    fun getBookmarkedMangas(): Flow<List<MangaEntity>>

    @Query("SELECT m.*, b.status AS category FROM mangas m INNER JOIN bookmarks b ON m.id = b.mangaId ORDER BY b.addedAt DESC")
    fun getSavedRows(): Flow<List<SavedRow>>

    @Query("SELECT * FROM bookmarks")
    suspend fun getAllBookmarks(): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookmarks(bookmarks: List<BookmarkEntity>)

    @Query("DELETE FROM bookmarks")
    suspend fun clearBookmarks()
}

/** Series that are followed: saved, and neither completed nor dropped. */
@Dao
interface UpdatesDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(update: SeriesUpdateEntity)

    @Query("SELECT * FROM series_updates")
    suspend fun getAll(): List<SeriesUpdateEntity>

    /** At most 999 ids per call (SQLite's limit on query arguments). */
    @Query("DELETE FROM series_updates WHERE mangaId IN (:ids)")
    suspend fun remove(ids: List<String>)

    @Query("UPDATE series_updates SET newCount = 0 WHERE mangaId = :mangaId")
    suspend fun dismiss(mangaId: String)

    @Query(
        "SELECT * FROM (SELECT m.*, u.latest AS latest, u.newCount AS newCount, u.foundAt AS foundAt, " +
            "MAX(IFNULL((SELECT MAX(chapterNumber) FROM chapter_progress p WHERE p.mangaId = u.mangaId), 0), " +
            "IFNULL((SELECT chapterNumber FROM reading_history h WHERE h.mangaId = u.mangaId), 0)) AS readUpTo " +
            "FROM series_updates u INNER JOIN mangas m ON m.id = u.mangaId " +
            "WHERE u.newCount > 0 AND u.mangaId IN (SELECT mangaId FROM bookmarks WHERE $FOLLOWED)) " +
            "WHERE latest > readUpTo ORDER BY foundAt DESC"
    )
    fun getPending(): Flow<List<SeriesUpdateRow>>

    companion object {
        const val FOLLOWED = "status NOT IN ('COMPLETED', 'DROPPED')"
    }
}

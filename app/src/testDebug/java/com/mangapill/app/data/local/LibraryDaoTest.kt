package com.mangapill.app.data.local

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Room queries behind History and My List, against a real (in-memory) SQLite database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    @After
    fun close() = db.close()

    private fun manga(id: String) =
        MangaEntity(id, "Title $id", id, "", "", "ONGOING", 0f, "", "test", 1f)

    @Test
    fun historyIsNewestFirstAndKeepsOneRowPerSeries() = runBlocking {
        db.mangaDao().insertMangas(listOf(manga("a"), manga("b")))
        db.historyDao().upsertHistory(ReadingHistoryEntity("a", "a-1", 1f, 0, 0f, lastReadAt = 1))
        db.historyDao().upsertHistory(ReadingHistoryEntity("b", "b-1", 1f, 0, 0f, lastReadAt = 2))
        db.historyDao().upsertHistory(ReadingHistoryEntity("a", "a-2", 2f, 3, 0.5f, lastReadAt = 3))

        val rows = db.historyDao().getHistoryRows().first()

        assertEquals(listOf("a" to "a-2", "b" to "b-1"), rows.map { it.manga.id to it.chapterId })
    }

    @Test
    fun removingABookmarkTakesItOutOfMyList() = runBlocking {
        db.mangaDao().insertManga(manga("a"))
        db.bookmarkDao().upsertBookmark(BookmarkEntity("a", "READING", addedAt = 1))
        assertEquals(listOf("a"), db.bookmarkDao().getBookmarkedMangas().first().map { it.id })

        db.bookmarkDao().deleteBookmark("a")

        assertEquals(emptyList<MangaEntity>(), db.bookmarkDao().getBookmarkedMangas().first())
    }
}

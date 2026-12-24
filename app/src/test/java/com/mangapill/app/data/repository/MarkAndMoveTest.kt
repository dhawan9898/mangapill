package com.mangapill.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.BookmarkStatus
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.prefs.AppPrefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Marking chapters by hand, and moving a series to another source. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class MarkAndMoveTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = AppPrefs(ctx)
    private val repo = MangaRepository(db, prefs)

    /** Newest first, as sources list them. */
    private fun list(manga: String, vararg numbers: Int) =
        numbers.sortedDescending().map { Chapter("$manga-c$it", manga, it.toFloat()) }

    private val chapters = list("m", *(1..10).toList().toIntArray())
    private fun ch(n: Int) = chapters.first { it.chapterNumber == n.toFloat() }

    @After fun close() = db.close()

    private fun progress(source: String = "s", manga: String = "m") = runBlocking { repo.seriesProgress(source, manga).first() }
    private fun read(list: List<Chapter> = chapters, source: String = "s", manga: String = "m") =
        progress(source, manga).readIds(list).map { it.substringAfter("-c").toInt() }.sorted()
    private fun next() = resumeTarget(chapters, progress())!!

    private fun open(n: Int, page: Int, percent: Float, source: String = "s", manga: String = "m") = runBlocking {
        repo.saveReadingHistory(source, ReadingHistory(manga, "$manga-c$n", n.toFloat(), page, percent))
    }

    @Test fun markingUpToAChapterMovesContinueToTheNext() = runBlocking {
        assertTrue(repo.setRead("s", "m", chapters, chapters.filter { it.chapterNumber <= 4f }, true))
        assertEquals(listOf(1, 2, 3, 4), read())
        assertEquals(ch(5), next().chapter)
    }

    @Test fun unmarkingOneChapterKeepsTheOthersAndTheLaterPlace() = runBlocking {
        repo.setRead("s", "m", chapters, chapters.filter { it.chapterNumber <= 6f }, true)
        repo.setRead("s", "m", chapters, listOf(ch(3)), false)
        assertEquals(listOf(1, 2, 4, 5, 6), read())
        assertEquals(ch(7), next().chapter)
    }

    @Test fun unmarkingTicksThatCameFromAnotherDevice() = runBlocking {
        // Only the place was synced: everything before it shows as read.
        db.historyDao().upsertHistory(ReadingHistoryEntity("s:m", "m-c5", 5f, 1, 100f, 1L))
        assertEquals(listOf(1, 2, 3, 4, 5), read())
        repo.setRead("s", "m", chapters, listOf(ch(2)), false)
        assertEquals(listOf(1, 3, 4, 5), read())
        // Reading on must not bring the old guess back.
        open(6, 1, 10f)
        assertEquals(listOf(1, 3, 4, 5), read())
    }

    @Test fun unmarkingEverythingLeavesNothingTicked() = runBlocking {
        repo.setRead("s", "m", chapters, chapters.filter { it.chapterNumber <= 6f }, true)
        repo.setRead("s", "m", chapters, chapters, false)
        assertEquals(emptyList<Int>(), read())
        assertEquals(ch(1), next().chapter)
        open(1, 2, 40f)
        assertEquals(emptyList<Int>(), read())
    }

    @Test fun unmarkingTheChapterTheSeriesStandsAtGoesBackToIt() = runBlocking {
        open(4, 3, 100f)
        repo.setRead("s", "m", chapters, listOf(ch(4)), false)
        assertEquals(ch(4), next().chapter)
        assertEquals(1, repo.startPageOf("s", "m", "m-c4"))
    }

    @Test fun nextUnreadCountsFromTheResumeChapter() {
        val ahead = unreadAhead(chapters, setOf("m-c5"), ch(4), 3)
        assertEquals(listOf(4f, 6f, 7f), ahead.map { it.chapterNumber })
    }

    private fun manga(source: String, id: String) = Manga(id, "Iron Tide", "", "", sourceId = source)

    @Test fun movingKeepsReadChaptersPlaceMyListAndDirection() = runBlocking {
        val from = manga("s", "m")
        val to = manga("t", "n")
        repo.toggleBookmark(from)
        repo.setBookmarkStatus(from, BookmarkStatus.PLAN_TO_READ)
        open(1, 3, 100f)
        open(2, 3, 100f)
        open(3, 2, 50f)
        prefs.setReaderMode(ReaderMode.WEBTOON)
        prefs.setSeriesReaderMode(from.key, ReaderMode.MANGA_RTL)
        prefs.setReaderMode(ReaderMode.WEBTOON)
        val there = list("n", 1, 2, 3, 4)

        assertTrue(repo.moveSeries(from, to, there))

        assertEquals(listOf(1, 2), read(there, "t", "n"))
        val target = resumeTarget(there, progress("t", "n"))!!
        assertEquals(3f, target.chapter.chapterNumber)
        assertEquals(2, repo.startPageOf("t", "n", "n-c3"))
        assertTrue(repo.isBookmarked("t", "n").first())
        assertEquals(BookmarkStatus.PLAN_TO_READ, repo.bookmarkStatus("t", "n").first())
        // Still stamped, so the category is synced under the new source.
        assertTrue(db.bookmarkDao().getBookmarkOnce(to.key)!!.updatedAt > 0)
        assertTrue(!repo.isBookmarked("s", "m").first())
        assertNull(progress().place)
        assertEquals(ReaderMode.MANGA_RTL, prefs.seriesReaderModes.value[to.key])
        assertEquals(ReaderMode.WEBTOON, prefs.readerMode.value)
        assertEquals(listOf("t:n"), repo.historyEntries().first().map { it.manga.key })
    }

    @Test fun movingWhenTheChapterIsMissingContinuesAfterTheNearestEarlierOne() = runBlocking {
        open(5, 2, 50f)
        val there = list("n", 1, 4, 6)
        assertTrue(repo.moveSeries(manga("s", "m"), manga("t", "n"), there))
        val target = resumeTarget(there, progress("t", "n"))!!
        assertEquals(6f, target.chapter.chapterNumber)
    }

    @Test fun movingAPlaceThatCameFromAnotherDeviceKeepsItsTicks() = runBlocking {
        db.historyDao().upsertHistory(ReadingHistoryEntity("s:m", "m-c5", 5f, 4, 50f, 1L))
        val there = list("n", 1, 2, 3, 4, 5, 6)
        assertTrue(repo.moveSeries(manga("s", "m"), manga("t", "n"), there))
        assertEquals(listOf(1, 2, 3, 4), read(there, "t", "n"))
        assertEquals(4, repo.startPageOf("t", "n", "n-c5"))
    }

    @Test fun movingBackFromAShorterSourceFindsEveryTick() = runBlocking {
        repo.setRead("s", "m", chapters, chapters, true)
        val there = list("n", 1, 2, 3)
        assertTrue(repo.moveSeries(manga("s", "m"), manga("t", "n"), there))
        assertTrue(repo.moveSeries(manga("t", "n"), manga("s", "m"), chapters))
        assertEquals((1..10).toList(), read())
    }

    @Test fun theMovedPlaceIsNewerThanAnythingSynced() = runBlocking {
        db.historyDao().upsertHistory(ReadingHistoryEntity("s:m", "m-c5", 5f, 1, 50f, 1L))
        db.historyDao().upsertHistory(ReadingHistoryEntity("t:n", "n-c1", 1f, 1, 50f, 1_000L))
        assertTrue(repo.moveSeries(manga("s", "m"), manga("t", "n"), list("n", 1, 5)))
        val place = progress("t", "n").place!!
        assertEquals(5f, place.chapterNumber)
        assertTrue(place.lastReadAt > 1_000L)
    }

    @Test fun movingToAnEmptyListChangesNothing() = runBlocking {
        open(5, 2, 50f)
        assertTrue(!repo.moveSeries(manga("s", "m"), manga("t", "n"), emptyList()))
        assertEquals("m-c5", progress().place?.chapterId)
    }
}

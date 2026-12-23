package com.mangapill.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.prefs.AppPrefs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReadingProgressTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = AppPrefs(ctx)
    private val repo = MangaRepository(db, prefs)
    private val chapters = (120 downTo 1).map { Chapter("c$it", "1", it.toFloat()) }

    @After fun close() = db.close()

    private suspend fun read(n: Int, page: Int = 1, percent: Float = 10f, at: Long = System.currentTimeMillis()) =
        repo.saveReadingHistory("mangadex", ReadingHistory("1", "c$n", n.toFloat(), page, percent, at))
    private suspend fun place() = repo.getReadingHistoryOnce("mangadex", "1")!!
    private suspend fun ticks() = repo.seriesProgress("mangadex", "1").first().readIds(chapters)

    @Test fun aLookBackKeepsThePlaceAndTheTicks() = runBlocking {
        read(99, 20, 100f, at = 1); read(100, 8, 40f, at = 2)
        read(1, 1, 5f, at = 3)
        assertEquals(100f to 8, place().chapterNumber to place().lastReadPage)
        assertEquals("The series still moves to the top of the history", 3L, place().lastReadAt)
        assertEquals(setOf("c99"), ticks())
        assertEquals("Each chapter has its own page", 8, repo.startPageOf("mangadex", "1", "c100"))
    }

    @Test fun finishingAnEarlierChapterMovesThePlace() = runBlocking {
        read(100, 8, 40f)
        read(5, 20, 100f)
        assertEquals(5f, place().chapterNumber)
        assertEquals(8, repo.startPageOf("mangadex", "1", "c100"))
    }

    @Test fun openingAFinishedChapterAgainKeepsItsTick() = runBlocking {
        read(1, 20, 100f); read(2, 3, 15f)
        assertEquals("Read again from the start", 1, repo.startPageOf("mangadex", "1", "c1"))
        read(1, 1, 5f)
        assertEquals(setOf("c1"), ticks())
    }

    @Test fun placeSyncedFromAnotherDeviceKeepsItsTicksWhenReadOnHere() = runBlocking {
        db.historyDao().upsertHistory(ReadingHistoryEntity("mangadex:1", "c10", 10f, 3, 30f, 1))
        assertEquals(9, ticks().size)
        read(12, 1, 5f)
        assertEquals((1..9).map { "c$it" }.toSet(), ticks())
    }

    @Test fun removingASeriesForgetsItsChaptersToo() = runBlocking {
        read(1, 20, 100f); db.historyDao().deleteHistory("mangadex:1")
        assertEquals(SeriesProgress.NONE, repo.seriesProgress("mangadex", "1").first())
        read(1, 20, 100f); repo.clearHistory()
        assertEquals(SeriesProgress.NONE, repo.seriesProgress("mangadex", "1").first())
    }

    @Test fun theLastPageIsSavedWhenTheReaderCloses() = runBlocking {
        val turn = launch(start = CoroutineStart.UNDISPATCHED) { read(7, 9, 50f) }
        turn.cancel(); turn.join()
        assertEquals(9, place().lastReadPage)
    }

    @Test fun unreadSeriesHasNoPlace() = runBlocking { assertNull(repo.getReadingHistoryOnce("mangadex", "1")) }

    @Test fun sortOrderIsKeptPerSeries() {
        prefs.setOldestFirst("a:1", true); prefs.setOldestFirst("a:2", true); prefs.setOldestFirst("a:1", false)
        assertFalse(AppPrefs(ctx).isOldestFirst("a:1"))
        assertTrue(AppPrefs(ctx).isOldestFirst("a:2"))
    }
}

package com.mangapill.app.data

import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.model.BookmarkStatus
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.updates.SeriesUpdates
import com.mangapill.app.data.updates.UpdateNotifications
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SeriesUpdatesTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val repo = MangaRepository(db, AppPrefs(ctx))
    private val out = HashMap<String, Int>()
    private val asked = ArrayList<String>()
    private val updates = SeriesUpdates(db, repo) { manga ->
        synchronized(asked) { asked += manga.id }
        val latest = out[manga.id] ?: throw IOException("down")
        (1..latest).map { Chapter("c$it", manga.id, it.toFloat()) }
    }

    @After fun close() = db.close()

    private fun manga(id: String) = Manga(id, "Title $id", id, "")
    private suspend fun follow(id: String, latest: Int, status: BookmarkStatus = BookmarkStatus.READING) {
        repo.toggleBookmark(manga(id))
        repo.setBookmarkStatus(manga(id), status)
        out[id] = latest
    }
    private suspend fun pending() = repo.newChapterUpdates().first().map { Triple(it.manga.id, it.count, it.latest) }
    private suspend fun read(id: String, chapter: Int) =
        repo.saveReadingHistory("mangapill", ReadingHistory(id, "c$chapter", chapter.toFloat(), 3, 100f))

    @Test fun onlyChaptersThatCameOutAfterTheFirstCheckAreNew() = runBlocking {
        follow("a", 10)
        assertEquals(0, updates.check().found)
        assertEquals(emptyList<Any>(), pending())
        out["a"] = 12
        assertEquals(1, updates.check().found)
        assertEquals(listOf(Triple("a", 2, 12f)), pending())
        // Nothing further: not announced again, still waiting.
        assertEquals(0, updates.check().found)
        out["a"] = 13
        updates.check()
        assertEquals(listOf(Triple("a", 3, 13f)), pending())
    }

    @Test fun readingThemClearsTheEntryAndPartlyReadCountsWhatIsLeft() = runBlocking {
        follow("a", 10); updates.check()
        out["a"] = 13; updates.check()
        read("a", 12)
        assertEquals(listOf(Triple("a", 1, 13f)), pending())
        read("a", 13)
        assertEquals(emptyList<Any>(), pending())
        out["a"] = 14; updates.check()
        assertEquals(listOf(Triple("a", 1, 14f)), pending())
    }

    @Test fun onlyReadingAndPlannedAreChecked() = runBlocking {
        follow("reading", 1)
        follow("planned", 1, BookmarkStatus.PLAN_TO_READ)
        follow("done", 1, BookmarkStatus.COMPLETED)
        follow("dropped", 1, BookmarkStatus.DROPPED)
        updates.check()
        assertEquals(setOf("reading", "planned"), asked.toSet())
        out["reading"] = 2; updates.check()
        repo.setBookmarkStatus(manga("reading"), BookmarkStatus.DROPPED)
        assertEquals(emptyList<Any>(), pending())
    }

    @Test fun aSourceThatFailsOrShrinksChangesNothing() = runBlocking {
        follow("a", 10); follow("b", 5); updates.check()
        out["a"] = 11; updates.check()
        out.remove("a")
        assertEquals(1, updates.check().failed)
        assertEquals(listOf(Triple("a", 1, 11f)), pending())
        out["a"] = 9; updates.check()
        out["a"] = 11; updates.check()
        assertEquals(listOf(Triple("a", 1, 11f)), pending())
        repo.dismissUpdate(manga("a"))
        assertEquals(emptyList<Any>(), pending())
    }

    @Test fun offlineNothingIsAsked() = runBlocking {
        follow("a", 1)
        repo.isOnline = { false }
        assertEquals(true, updates.check().offline)
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun oneNotificationListsWhatIsWaiting() = runBlocking {
        follow("a", 1); follow("b", 1); updates.check()
        out["a"] = 2; out["b"] = 4; updates.check()
        shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        UpdateNotifications.show(ctx, repo.newChapterUpdates().first())
        val posted = shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("New chapters in 2 series", posted.extras.getCharSequence("android.title").toString())
    }
}

package com.mangapill.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.backup.Backup
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.ReadMarkEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.repository.moveSeries
import com.mangapill.app.data.repository.setRead
import com.mangapill.app.data.sync.LibrarySync
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Read ticks where two histories of one series meet: another device, a backup file, another source. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class JoinedProgressTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val databases = ArrayList<AppDatabase>()
    private val prefs = AppPrefs(ctx)

    private fun database() = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build().also { databases += it }

    private val db = database()
    private val repo = MangaRepository(db, prefs)

    @After fun close() = databases.forEach { it.close() }

    private fun chapters(manga: String = "m") = (70 downTo 1).map { Chapter("$manga-c$it", manga, it.toFloat()) }

    private suspend fun open(n: Int, percent: Float = 100f, on: MangaRepository = repo, at: Long = n.toLong()) =
        on.saveReadingHistory("s", ReadingHistory("m", "m-c$n", n.toFloat(), 1, percent, at))

    private suspend fun ticks(source: String = "s", manga: String = "m", on: MangaRepository = repo) =
        on.seriesProgress(source, manga).first().readIds(chapters(manga)).map { it.substringAfter("-c").toInt() }.sorted()

    private fun state(vararg places: ReadingHistoryEntity) = mapOf<String, Any?>(
        "history" to JSONArray(places.map {
            JSONObject().put("mangaId", it.mangaId).put("chapterId", it.chapterId).put("chapterNumber", it.chapterNumber.toDouble())
                .put("lastReadPage", it.lastReadPage).put("scrollPercentage", it.scrollPercentage.toDouble()).put("lastReadAt", it.lastReadAt)
        })
    )

    private fun place(n: Int, percent: Float, at: Long, key: String = "s:m") =
        ReadingHistoryEntity(key, "${key.substringAfter(':')}-c$n", n.toFloat(), 1, percent, at)

    // ---- another device -------------------------------------------------------------------------

    @Test fun chaptersReadOnAnotherDeviceAreTickedHere() = runBlocking {
        for (n in 1..3) open(n)
        LibrarySync.write(db, prefs, state(place(50, 100f, 900)))
        assertEquals((1..50).toList(), ticks())
        open(51, 10f, at = 901)
        assertEquals("reading on keeps the chapter finished over there", (1..50).toList(), ticks())
    }

    @Test fun aSeriesFromBeforeTheUpdateKeepsUpWithTheOtherDevice() = runBlocking {
        db.historyDao().upsertHistory(place(40, 30f, 5))
        open(40, 60f, at = 6)
        LibrarySync.write(db, prefs, state(place(60, 20f, 900)))
        assertEquals((1..59).toList(), ticks())
    }

    @Test fun skippedChaptersAreNotTickedByASync() = runBlocking {
        open(30)
        LibrarySync.write(db, prefs, state(place(31, 100f, 900)))
        assertEquals(listOf(30, 31), ticks())
    }

    @Test fun aChapterUntickedByHandStaysUnticked() = runBlocking {
        for (n in 1..5) open(n)
        repo.setRead("s", "m", chapters(), chapters().filter { it.chapterNumber == 2f }, false)
        LibrarySync.write(db, prefs, state(place(9, 100f, System.currentTimeMillis() + 1000)))
        assertEquals(listOf(1, 3, 4, 5, 9), ticks())
    }

    @Test fun aSyncThatBringsNothingNewLeavesTheTicksAlone() = runBlocking {
        open(30)
        LibrarySync.write(db, prefs, LibrarySync.read(db, prefs))
        assertEquals(listOf(30), ticks())
        assertEquals(null, db.historyDao().getReadMarkOnce("s:m"))
    }

    @Test fun whatWasReadOrSavedWhileTheSyncFinishedSurvivesIt() = runBlocking {
        open(1, 10f)
        val seen = LibrarySync.read(db, prefs)
        // After the sync read the library and before it wrote the result:
        open(1, 80f, at = 500)
        repo.saveReadingHistory("s", ReadingHistory("other", "o1", 1f, 1, 10f, 600))
        repo.toggleBookmark(Manga("other", "Other", "", "", sourceId = "s"))
        LibrarySync.write(db, prefs, seen, seen)
        assertEquals(80f, db.historyDao().getHistoryOnce("s:m")!!.scrollPercentage)
        assertNotNull(db.historyDao().getHistoryOnce("s:other"))
        assertNotNull(db.bookmarkDao().getBookmarkOnce("s:other"))
    }

    @Test fun aRemovalFromAnotherDeviceStillArrives() = runBlocking {
        open(1)
        val seen = LibrarySync.read(db, prefs)
        LibrarySync.write(db, prefs, state(), seen)
        assertEquals(null, db.historyDao().getHistoryOnce("s:m"))
        assertEquals(emptyList<Int>(), ticks())
    }

    // ---- a backup file --------------------------------------------------------------------------

    @Test fun anOlderBackupDoesNotTakeTicksAway() = runBlocking {
        for (n in 1..10) open(n)
        val file = Backup(db, prefs).export()
        val phone = database()
        // This phone got its place from a sync: everything before chapter 50 shows as read.
        phone.historyDao().upsertHistory(place(50, 40f, 900))
        Backup(phone, prefs).restore(file)
        assertEquals((1..49).toList(), ticks(on = MangaRepository(phone, prefs)))
        assertEquals("m-c50", phone.historyDao().getHistoryOnce("s:m")!!.chapterId)
    }

    @Test fun aBackupThatKnowsOnlyThePlaceStillTicksWhatCameBeforeIt() = runBlocking {
        db.historyDao().upsertHistory(place(50, 100f, 100))
        val file = Backup(db, prefs).export()
        for (newerHere in listOf(false, true)) {
            val phone = database()
            val there = MangaRepository(phone, prefs)
            open(3, on = there, at = if (newerHere) 900 else 1)
            Backup(phone, prefs).restore(file)
            assertEquals((1..50).toList(), ticks(on = there))
        }
    }

    // ---- another source -------------------------------------------------------------------------

    @Test fun movingOntoASeriesKnownOnlyByItsPlaceKeepsBothSetsOfTicks() = runBlocking {
        for (n in 1..10) open(n)
        db.historyDao().upsertHistory(place(50, 20f, 5, "t:n"))
        repo.moveSeries(Manga("m", "M", "", "", sourceId = "s"), Manga("n", "N", "", "", sourceId = "t"), chapters("n"))
        assertEquals((1..49).toList(), ticks("t", "n"))
        assertEquals("n-c50", db.historyDao().getHistoryOnce("t:n")!!.chapterId)
    }

    @Test fun movingKeepsTheFurtherPageOfAChapterStartedAtBoth() = runBlocking {
        open(4, 10f, at = 1)
        repo.saveReadingHistory("t", ReadingHistory("n", "n-c4", 4f, 9, 90f, 50))
        db.historyDao().upsertReadMark(ReadMarkEntity("t:n", 0f))
        repo.moveSeries(Manga("m", "M", "", "", sourceId = "s"), Manga("n", "N", "", "", sourceId = "t"), chapters("n"))
        assertEquals(9, db.historyDao().getChapterProgressOnce("t:n", "n-c4")!!.lastReadPage)
    }
}

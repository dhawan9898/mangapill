package com.mangapill.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.backup.Backup
import com.mangapill.app.data.backup.BackupException
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.BookmarkEntity
import com.mangapill.app.data.local.ChapterProgressEntity
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.local.ReadMarkEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.sync.LibrarySync
import com.mangapill.app.ui.screens.reader.PageFit
import com.mangapill.app.ui.screens.reader.ReaderPrefs
import com.mangapill.app.ui.theme.AppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BackupTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = database()
    private val prefs = AppPrefs(ctx)
    private val kavita = "http://192.168.1.5:5000/api/opds/SECRETKEY1"
    private val series = "opds-k1:s:$kavita/series/3"
    private val chapter = "p:20:$kavita/image?chapterId=9&pageNumber={pageNumber}"

    private fun database() = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()

    @After fun close() = db.close()

    /** As after installing on a new phone. */
    private fun newPhone(): Pair<AppDatabase, AppPrefs> {
        listOf("mangapill_prefs", "mangapill_rails").forEach { ctx.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        return database() to AppPrefs(ctx)
    }

    private suspend fun add(into: AppDatabase, id: String, chapterId: String, at: Long, status: String = "READING") {
        into.mangaDao().insertManga(MangaEntity(id, "Title", id.substringAfter(':'), "cover", "", "ONGOING", 0f, "", id.substringBefore(':'), 0f))
        into.historyDao().upsertHistory(ReadingHistoryEntity(id, chapterId, 4f, 7, 50f, at))
        into.historyDao().upsertChapterProgress(ChapterProgressEntity(id, chapterId, 4f, 7, 50f, false, at))
        into.historyDao().upsertReadMark(ReadMarkEntity(id, 3f))
        into.bookmarkDao().upsertBookmark(BookmarkEntity(id, status, at, at + 1))
    }

    @Test fun everythingComesBackOnANewPhone() = runBlocking {
        add(db, "mangapill:1", "c4", 1000, "COMPLETED")
        prefs.setTheme(AppTheme.LIGHT)
        prefs.setSeriesReaderMode("mangapill:1", ReaderMode.MANGA_RTL)
        prefs.setReaderMode(ReaderMode.WEBTOON)
        prefs.setOldestFirst("mangapill:1", true)
        prefs.addNotInterested("mangapill:9")
        val reader = ReaderPrefs.get(ctx).apply { setPageFit(PageFit.WIDTH); setVolumeKeys(true) }
        val file = Backup(db, prefs, reader = reader).export()
        reader.setPageFit(PageFit.SCREEN); reader.setVolumeKeys(false)

        val (fresh, freshPrefs) = newPhone()
        val result = Backup(fresh, freshPrefs, reader = reader).restore(file)
        assertEquals(PageFit.WIDTH to true, reader.pageFit.value to reader.volumeKeys.value)
        assertEquals(1 to 1, result.saved to result.history)
        assertEquals("Title", fresh.mangaDao().getMangaById("mangapill:1")!!.title)
        assertEquals(BookmarkEntity("mangapill:1", "COMPLETED", 1000, 1001), fresh.bookmarkDao().getBookmarkOnce("mangapill:1"))
        assertEquals(db.historyDao().getAllHistory(), fresh.historyDao().getAllHistory())
        assertEquals(db.historyDao().getAllChapterProgress(), fresh.historyDao().getAllChapterProgress())
        assertEquals(db.historyDao().getAllReadMarks(), fresh.historyDao().getAllReadMarks())
        assertEquals(AppTheme.LIGHT, freshPrefs.theme.value)
        assertEquals(ReaderMode.WEBTOON, freshPrefs.readerMode.value)
        assertEquals(ReaderMode.MANGA_RTL, freshPrefs.seriesReaderModes.value["mangapill:1"])
        assertTrue(freshPrefs.isOldestFirst("mangapill:1"))
        assertEquals(setOf("mangapill:9"), freshPrefs.notInterested.value)
        fresh.close()
    }

    @Test fun restoringKeepsWhatIsNewerHereAndRemovesNothing() = runBlocking {
        add(db, "mangapill:1", "c4", 1000)
        val file = Backup(db, prefs).export()
        db.historyDao().upsertHistory(ReadingHistoryEntity("mangapill:1", "c9", 9f, 1, 0f, 5000))
        db.historyDao().upsertChapterProgress(ChapterProgressEntity("mangapill:1", "c4", 4f, 20, 100f, true, 4000))
        db.bookmarkDao().upsertBookmark(BookmarkEntity("mangapill:1", "DROPPED", 1000, 9000))
        add(db, "mangapill:2", "c1", 3000)

        Backup(db, prefs).restore(file)
        assertEquals("c9", db.historyDao().getHistoryOnce("mangapill:1")!!.chapterId)
        assertEquals(true to 20, db.historyDao().getChapterProgressOnce("mangapill:1", "c4")!!.let { it.finished to it.lastReadPage })
        assertEquals("DROPPED", db.bookmarkDao().getBookmarkOnce("mangapill:1")!!.status)
        assertEquals(2, db.bookmarkDao().getAllBookmarks().size)
    }

    @Test fun noPasswordKeyOrPrivateAddressGetsIntoTheFile() = runBlocking {
        prefs.saveOpdsServer(OpdsServer("k1", "Kavita", kavita))
        prefs.saveOpdsServer(OpdsServer("k2", "Komga", "http://komga.example:25600/opds/v1.2/catalog", "alice-user", "hunter2pass"))
        add(db, series, chapter, 5)
        prefs.setSeriesReaderMode(series, ReaderMode.MANGA_RTL)
        prefs.setOldestFirst(series, true)
        prefs.addNotInterested(series)
        val file = Backup(db, prefs).export()
        for (secret in listOf("SECRETKEY1", "192.168", "hunter2pass", "alice-user")) assertFalse(secret, secret in file)
    }

    @Test fun aServerWithAKeyIsAddedAgainByHandAndItsReadingComesBack() = runBlocking {
        prefs.saveOpdsServer(OpdsServer("k1", "Kavita", kavita))
        add(db, series, chapter, 5)
        val file = Backup(db, prefs).export()

        val (fresh, freshPrefs) = newPhone()
        assertEquals(listOf("Kavita"), Backup(fresh, freshPrefs).restore(file).serversToAdd)
        assertTrue(freshPrefs.opdsServers.value.isEmpty())

        val added = freshPrefs.reconnected(OpdsServer("new1", "Kavita again", kavita))
        assertEquals("k1", added.id)
        freshPrefs.saveOpdsServer(added)
        LibrarySync.restoreIds(fresh, freshPrefs)
        assertEquals(chapter, fresh.historyDao().getHistoryOnce(series)!!.chapterId)
        assertEquals(listOf(chapter), fresh.historyDao().getChapterProgress(series).first().map { it.chapterId })
        assertEquals(listOf(series), fresh.historyDao().getAllReadMarks().map { it.mangaId })
        assertEquals(listOf(series), fresh.bookmarkDao().getAllBookmarks().map { it.mangaId })
        assertEquals(1, fresh.historyDao().getAllChapterProgress().size)
        freshPrefs.removeOpdsServer("k1")
        fresh.close()
    }

    @Test fun aServerWithoutSignInIsSetUpByTheRestore() = runBlocking {
        val open = "http://komga.example:25600/opds/v1.2/catalog"
        prefs.saveOpdsServer(OpdsServer("o1", "Komga", open))
        add(db, "opds-o1:s:$open/series/1", "p:3:$open/pages/1?n={pageNumber}", 5)
        val file = Backup(db, prefs).export()

        val (fresh, freshPrefs) = newPhone()
        assertEquals(emptyList<String>(), Backup(fresh, freshPrefs).restore(file).serversToAdd)
        assertEquals(listOf("o1"), freshPrefs.opdsServers.value.map { it.id })
        assertEquals(listOf("opds-o1:s:$open/series/1"), fresh.historyDao().getAllHistory().map { it.mangaId })
        freshPrefs.removeOpdsServer("o1")
        fresh.close()
    }

    @Test fun aServerAlreadySetUpUnderAnotherIdTakesTheFilesTitles() = runBlocking {
        val open = "http://komga.example:25600/opds/v1.2/catalog"
        prefs.saveOpdsServer(OpdsServer("o1", "Komga", open))
        val chapter = "p:3:$open/pages/1?n={pageNumber}"
        add(db, "opds-o1:s:$open/series/1", chapter, 5)
        val file = Backup(db, prefs).export()

        val (fresh, freshPrefs) = newPhone()
        freshPrefs.saveOpdsServer(OpdsServer("o2", "Komga", open))
        Backup(fresh, freshPrefs).restore(file)
        val id = "opds-o2:s:$open/series/1"
        assertEquals(listOf(id), fresh.historyDao().getAllHistory().map { it.mangaId })
        assertEquals(listOf(id), fresh.bookmarkDao().getAllBookmarks().map { it.mangaId })
        assertEquals(chapter, fresh.historyDao().getHistoryOnce(id)!!.chapterId)
        assertEquals(listOf(id), fresh.historyDao().getAllChapterProgress().map { it.mangaId })
        freshPrefs.removeOpdsServer("o2")
        fresh.close()
    }

    @Test fun passwordsInAnAddressAreNotWritten() = runBlocking {
        val url = "https://comics.example/opds?user=alice-user&pwd=hunter2pass"
        prefs.saveOpdsServer(OpdsServer("q1", "Q", url))
        add(db, "opds-q1:s:$url&series=3", "p:2:$url&page={pageNumber}", 5)
        val file = Backup(db, prefs).export()
        for (secret in listOf("hunter2pass", "alice-user")) assertFalse(secret, secret in file)
        prefs.removeOpdsServer("q1")
    }

    @Test fun otherFilesAreRefusedAndChangeNothing() = runBlocking {
        add(db, "mangapill:1", "c4", 1000)
        val backup = Backup(db, prefs)
        for (bad in listOf("", "not json", "{}", """{"app":"other"}""", """{"app":"mangapill","format":99}""", "[1,2]")) {
            assertThrows(bad, BackupException::class.java) { runBlocking { backup.restore(bad) } }
        }
        // Damaged entries are skipped, the rest is restored.
        val result = backup.restore("""{"app":"mangapill","format":1,"history":[1,{}],"bookmarks":[{"mangaId":""},{"mangaId":"mangapill:2","addedAt":1}]}""")
        assertEquals(1 to 0, result.saved to result.history)
        assertEquals(2, db.bookmarkDao().getAllBookmarks().size)
    }
}

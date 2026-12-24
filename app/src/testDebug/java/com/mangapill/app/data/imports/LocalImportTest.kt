package com.mangapill.app.data.imports

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.ErrorReporter
import com.mangapill.app.data.backup.Backup
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.BookmarkEntity
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.scraper.LocalScraper
import com.mangapill.app.data.sync.LibrarySync
import com.mangapill.app.data.updates.SeriesUpdates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Importing the reader's own comic files, from real ZIPs, and what must never happen to them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LocalImportTest {
    @get:Rule val folder = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val root by lazy { folder.newFolder("imported") }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private fun library(limits: ImportLimits = ImportLimits(), free: () -> Long = { Long.MAX_VALUE / 2 }) =
        LocalLibrary(root, db, scope, limits, free)

    private fun picture(mark: String) = byteArrayOf(0x89.toByte()) + "PNG\r\n$mark".toByteArray()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun comic(mark: String) = zip("1.png" to picture("$mark-1"), "2.png" to picture("$mark-2"))

    private class Bytes(val file: String, val bytes: ByteArray) : ImportSource {
        var released = false
        override fun name() = file
        override fun size() = bytes.size.toLong()
        override fun open(): InputStream = ByteArrayInputStream(bytes)
        override fun release() {
            released = true
        }
    }

    private suspend fun LocalLibrary.run(vararg sources: ImportSource): ImportStatus = runAll(sources.asList())

    private suspend fun LocalLibrary.runAll(sources: List<ImportSource>): ImportStatus {
        import(sources)
        return withTimeout(30_000) { status.first { !it.running } }
    }

    /** Every file under the library, however deep. */
    private fun stored() = root.walkTopDown().filter { it.isFile }.toList()

    private fun mark(file: File) = file.readText(Charsets.ISO_8859_1).substringAfter("PNG\r\n")

    // ---- importing ------------------------------------------------------------------------------

    @Test fun pagesAreTakenInNaturalOrderAndOtherEntriesIgnored() = runBlocking {
        val library = library()
        val archive = zip(
            "p10.png" to picture("ten"), "p2.png" to picture("two"), "p1.png" to picture("one"),
            "__MACOSX/p1.png" to picture("mac"), ".hidden.png" to picture("dot"), "notes.txt" to "hello".toByteArray()
        )
        val status = library.run(Bytes("Series v01.cbz", archive))

        assertEquals(1, status.added)
        assertEquals(emptyList<ImportError>(), status.errors)
        val book = library.titles().single().books.single()
        assertEquals(listOf("0001.png", "0002.png", "0003.png"), book.pages)
        assertEquals(listOf("one", "two", "ten"), book.pageFiles.map(::mark))
        assertEquals("only the pages and the book's description are kept", 4, stored().size)
    }

    @Test fun booksOfOneSeriesBecomeOneTitleInNumberOrder() = runBlocking {
        val library = library()
        val sources = listOf("Series v10.cbz", "Series v2.cbz", "series_v01.cbz", "Other c1.zip").map { Bytes(it, comic(it)) }
        library.runAll(sources)

        assertTrue(sources.all { it.released })
        val titles = library.titles()
        assertEquals(listOf("Other", "Series"), titles.map { it.name })
        val series = titles.last()
        val chapters = series.chapters()
        assertEquals("newest first", listOf("Volume 10", "Volume 2", "Volume 1"), chapters.map { it.title })
        assertEquals(listOf(10f, 2f, 1f), chapters.map { it.chapterNumber })
        val row = db.mangaDao().getMangaById("local:${series.seriesId}")!!
        assertEquals("Series", row.title)
        assertEquals("the cover is the first page", "series_v01.cbz-1", mark(File(android.net.Uri.parse(row.coverImage).path!!)))
    }

    @Test fun numbersThatDoNotCountUpwardsAreReplacedByTheOrder() = runBlocking {
        val library = library()
        library.run(Bytes("Series v01.cbz", comic("a")), Bytes("Series c001.cbz", comic("b")))
        assertEquals(listOf(2f, 1f), library.titles().single().chapters().map { it.chapterNumber })
    }

    @Test fun theSameFileTwiceIsOneBook() = runBlocking {
        val library = library()
        val status = library.run(Bytes("Series v01.cbz", comic("a")), Bytes("Series v01.cbz", comic("a")))
        assertEquals(1, status.added)
        assertEquals(1, status.alreadyThere)
        assertEquals(1, library.titles().single().books.size)
    }

    @Test fun differentPagesUnderTheSameNameAreBothKept() = runBlocking {
        val library = library()
        library.run(Bytes("01.cbz", comic("a")), Bytes("01.cbz", comic("b")))
        assertEquals(2, library.titles().single().books.size)
    }

    // ---- files that must not get in -------------------------------------------------------------

    @Test fun entryNamesAreNeverUsedAsPaths() = runBlocking {
        val library = library()
        library.run(Bytes("Series v01.cbz", zip("../../../escape.png" to picture("up"), "/abs.png" to picture("abs"), "ok/1.png" to picture("ok"))))
        // ".." is a hidden name, so that entry is skipped; the others are numbered like any page.
        assertEquals(listOf("0001.png", "0002.png"), library.titles().single().books.single().pages)
        assertFalse(folder.root.walkTopDown().any { it.name == "escape.png" || it.name == "abs.png" })
    }

    @Test fun archivesPastTheLimitsLeaveNothing() = runBlocking {
        val big = picture("x".repeat(5_000))
        val small = picture("x")
        val cases = listOf(
            ImportLimits(maxPageBytes = 1_000) to zip("1.png" to big),
            ImportLimits(maxBookBytes = 6_000) to zip("1.png" to big, "2.png" to big),
            ImportLimits(maxPages = 2) to zip("1.png" to small, "2.png" to small, "3.png" to small),
            ImportLimits(maxEntries = 2) to zip("1.png" to small, "a.txt" to small, "b.txt" to small),
            ImportLimits(maxArchiveBytes = 10) to zip("1.png" to small)
        )
        cases.forEach { (limits, archive) ->
            val status = library(limits).run(Bytes("Series v01.cbz", archive))
            assertEquals("$limits", 0, status.added)
            assertEquals("$limits", "Series v01.cbz", status.errors.single().file)
            assertEquals("$limits", emptyList<File>(), stored())
        }
    }

    @Test fun eachBadFileSaysWhyAndTheGoodOnesStillArrive() = runBlocking {
        val library = library()
        val truncated = comic("t").copyOf(60)
        val status = library.run(
            Bytes("a.cbr", "Rar!\u001a\u0007\u0000".toByteArray()),
            Bytes("b.pdf", "%PDF-1.7".toByteArray()),
            Bytes("c.cbz", "just text".toByteArray()),
            Bytes("d.cbz", truncated),
            Bytes("e.zip", zip("readme.txt" to "no".toByteArray())),
            Bytes("f.cbz", zip("1.jpg" to "<html>blocked</html>".toByteArray())),
            Bytes("Good v01.cbr", comic("good"))
        )
        assertEquals("a CBR that is really a ZIP is read", 1, status.added)
        val reasons = status.errors.associate { it.file to it.reason }
        assertEquals(setOf("a.cbr", "b.pdf", "c.cbz", "d.cbz", "e.zip", "f.cbz"), reasons.keys)
        assertTrue(reasons.getValue("a.cbr").startsWith("RAR"))
        assertTrue(reasons.getValue("b.pdf").startsWith("PDF"))
        assertTrue(reasons.getValue("c.cbz").contains("not a CBZ or ZIP"))
        assertTrue(reasons.getValue("d.cbz").contains("damaged"))
        assertTrue(reasons.getValue("e.zip").contains("No pictures"))
        assertTrue(reasons.getValue("f.cbz").contains("not a picture"))
        assertEquals("Good", library.titles().single().name)
        assertEquals(3, stored().size)
    }

    @Test fun aFullPhoneIsSaidSo() = runBlocking {
        val status = library(free = { 1_000L }).run(Bytes("Series v01.cbz", comic("a")))
        assertEquals(ComicArchive.NO_SPACE, status.errors.single().reason)
        assertEquals(emptyList<File>(), stored())
    }

    @Test fun aFileThatStopsHalfWayLeavesNoBook() = runBlocking {
        val bytes = comic("a")
        val broken = object : ImportSource {
            override fun name() = "Series v01.cbz"
            override fun size() = -1L
            override fun open() = object : InputStream() {
                var at = 0
                override fun read(): Int = if (at < 40) bytes[at++].toInt() and 0xFF else throw IOException("gone")
            }
        }
        val library = library()
        val status = library.run(broken)
        assertEquals(1, status.errors.size)
        assertEquals(emptyList<File>(), stored())
        assertEquals(emptyList<LocalTitle>(), library.titles())
    }

    @Test fun cancellingStopsAndLeavesNoHalfBook() = runBlocking {
        val library = library()
        val endless = object : ImportSource {
            override fun name() = "Big v01.cbz"
            override fun size() = -1L
            override fun open() = object : InputStream() {
                var first = true
                override fun read(): Int = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    Thread.sleep(5)
                    b.fill(0, off, off + len)
                    if (first) "PK".toByteArray().copyInto(b, off)
                    first = false
                    return len.coerceAtMost(1024)
                }
            }
        }
        val waiting = Bytes("Next v01.cbz", comic("n"))
        library.import(listOf(endless, waiting))
        withTimeout(10_000) { library.status.first { it.current == "Big v01.cbz" } }
        library.cancel()
        val status = withTimeout(10_000) { library.status.first { !it.running } }
        assertTrue(status.cancelled)
        assertTrue(waiting.released)
        assertEquals(0, status.added)
        assertEquals(emptyList<File>(), stored())
    }

    @Test fun whatAKilledImportLeftIsCleared() = runBlocking {
        val half = File(root, "staging/123/book").apply { mkdirs() }
        File(half, "0001.png").writeBytes(picture("half"))
        val library = library()
        library.reconcile()
        assertEquals(emptyList<File>(), stored())
        assertEquals(emptyList<LocalTitle>(), library.titles())
    }

    @Test fun aStoredSeriesGetsItsRowBack() = runBlocking {
        library().run(Bytes("Series v01.cbz", comic("a")))
        val key = "local:${library().titles().single().seriesId}"
        db.mangaDao().deleteManga(key)
        library().reconcile()
        assertNotNull(db.mangaDao().getMangaById(key))
    }

    @Test fun dotSlashEntriesArePagesAndDeletingFreesTheFiles() = runBlocking {
        val library = library()
        library.run(Bytes("Series v01.cbz", zip("./1.png" to picture("one"))))
        val title = library.titles().single()
        assertEquals(1, title.books.single().pages.size)
        assertTrue(library.deleteTitle(title.seriesId))
        assertEquals(emptyList<File>(), stored())
    }

    @Test fun savedProgressIsRenumberedWhenBooksChange() = runBlocking {
        val library = library()
        library.run(Bytes("Series v01.cbz", comic("a")), Bytes("Series v02.cbz", comic("b")))
        val title = library.titles().single()
        val key = "local:${title.seriesId}"
        val second = title.chapters().first()
        db.historyDao().upsertHistory(ReadingHistoryEntity(key, second.id, second.chapterNumber, 1, 10f, 5))
        // A loose chapter makes the numbers in the names stop counting upwards: 1, 2, 3 instead.
        library.run(Bytes("Series c001.cbz", comic("c")))
        val now = library.title(title.seriesId)!!.chapters().first { it.id == second.id }
        assertEquals(now.chapterNumber, db.historyDao().getHistoryOnce(key)!!.chapterNumber)
    }

    @Test fun anInterruptedImportIsReportedAtTheNextStart() = runBlocking {
        File(root, "pending").writeText("Big v01.cbz")
        val library = library()
        library.reconcile()
        assertEquals("Big v01.cbz", library.status.value.errors.single().file)
        assertEquals(emptyList<File>(), stored())
    }

    // ---- reading, and what never leaves the phone -------------------------------------------------

    private suspend fun imported(repo: MangaRepository): Pair<String, List<Chapter>> {
        repo.local!!.run(Bytes("Series v01.cbz", comic("a")), Bytes("Series v02.cbz", comic("b")))
        val id = repo.local!!.titles().single().seriesId
        return id to repo.getChapterList(LocalScraper.ID, id)
    }

    private suspend fun MangaRepository.read(id: String, chapter: Chapter, at: Long, percent: Float = 100f) =
        saveReadingHistory(LocalScraper.ID, ReadingHistory(id, chapter.id, chapter.chapterNumber, 2, percent, at))

    private suspend fun website(repo: MangaRepository, title: String) {
        db.mangaDao().insertManga(MangaEntity("mangapill:1", title, "s", "", "", "ONGOING", 0f, "", "mangapill", 1f))
        db.historyDao().upsertHistory(ReadingHistoryEntity("mangapill:1", "c1", 1f, 1, 10f, 5))
        db.bookmarkDao().upsertBookmark(BookmarkEntity("mangapill:1", "READING", 5))
        assertNotNull(repo)
    }

    @Test fun anImportedTitleOpensLikeAnyOtherWithProgressAndTicks() = runBlocking {
        val repo = MangaRepository(db, AppPrefs(ctx), local = library())
        val (id, chapters) = imported(repo)
        assertEquals("Series", repo.getMangaDetails(LocalScraper.ID, id).title)
        val first = chapters.last()
        val pages = repo.loadChapter(LocalScraper.ID, id, first.id, first.chapterNumber).pages
        assertEquals(listOf(1, 2), pages.map { it.pageNumber })
        assertEquals("a-1", mark(File(android.net.Uri.parse(pages.first().imageUrl).path!!)))

        repo.read(id, first, at = 10)
        assertEquals(setOf(first.id), repo.seriesProgress(LocalScraper.ID, id).first().readIds(chapters))
        assertEquals("Series", repo.historyEntries().first().single().manga.title)
        assertTrue(repo.moveTargets(LocalScraper.ID).isEmpty())
        assertEquals(emptyList<Any>(), repo.sources.filter { it.id == LocalScraper.ID })
    }

    @Test fun aWebsiteTitleOfTheSameNameStaysSeparate() = runBlocking {
        val repo = MangaRepository(db, AppPrefs(ctx), local = library())
        val (id, chapters) = imported(repo)
        repo.read(id, chapters.last(), at = 10)
        website(repo, "Series")

        val entries = repo.historyEntries().first()
        assertEquals(setOf(LocalScraper.ID, "mangapill"), entries.map { it.manga.sourceId }.toSet())
        repo.removeFromHistory(entries.first { it.manga.sourceId == "mangapill" }.manga)
        assertEquals(listOf(LocalScraper.ID), repo.historyEntries().first().map { it.manga.sourceId })
    }

    @Test fun syncNeitherSendsNorRemovesImportedTitles() = runBlocking {
        val prefs = AppPrefs(ctx)
        val repo = MangaRepository(db, prefs, local = library())
        val (id, chapters) = imported(repo)
        val key = "local:$id"
        repo.read(id, chapters.last(), at = 10)
        repo.toggleBookmark(repo.getMangaDetails(LocalScraper.ID, id))
        repo.setBookmarkStatus(repo.getMangaDetails(LocalScraper.ID, id), com.mangapill.app.data.model.BookmarkStatus.PLAN_TO_READ)
        website(repo, "Web")

        val sent = LibrarySync.read(db, prefs)
        val text = sent.values.joinToString { it.toString() }
        assertTrue(text, "mangapill:1" in text)
        assertFalse(text, "local:" in text || id in text || "Series" in text)

        // Another device removed everything it knew of, and (wrongly) knows an imported title.
        val other = JSONObject().put("mangaId", "local:lt-0000000000000000").put("chapterId", "x").put("lastReadAt", 99)
            .put("addedAt", 99)
        LibrarySync.write(db, prefs, mapOf("history" to JSONArray().put(other), "bookmarks" to JSONArray().put(other)), sent)

        assertEquals(listOf(key), db.historyDao().getAllHistory().map { it.mangaId })
        assertEquals(listOf(key), db.bookmarkDao().getAllBookmarks().map { it.mangaId })
        assertEquals(1, db.historyDao().getChapterRows(key).size)
        val cleaned = LibrarySync.upgrade("titles", JSONObject().put(key, JSONObject()).put("s:1", JSONObject())) as JSONObject
        assertEquals(listOf("s:1"), cleaned.keys().asSequence().toList())
    }

    @Test fun backupsAndReportsLeaveImportedTitlesOut() = runBlocking {
        val prefs = AppPrefs(ctx)
        val repo = MangaRepository(db, prefs, local = library())
        val (id, chapters) = imported(repo)
        val key = "local:$id"
        repo.read(id, chapters.last(), at = 10)
        repo.toggleBookmark(repo.getMangaDetails(LocalScraper.ID, id))
        prefs.setSeriesReaderMode(key, com.mangapill.app.data.model.ReaderMode.MANGA_RTL)
        prefs.setOldestFirst(key, true)
        website(repo, "Web")

        val file = Backup(db, prefs).export()
        assertTrue("mangapill:1" in file)
        assertFalse(file, "local:" in file || id in file || chapters.first().id in file)

        val scrubbed = ErrorReporter.scrubUrls("open failed: /data/files/imported/books/${chapters.first().id}/0001.png for $key")
        assertFalse(scrubbed, id in scrubbed || chapters.first().id in scrubbed)
    }

    @Test fun updateChecksAndCleanupLeaveImportedTitlesAlone() = runBlocking {
        val prefs = AppPrefs(ctx)
        val repo = MangaRepository(db, prefs, local = library())
        val (id, _) = imported(repo)
        repo.toggleBookmark(repo.getMangaDetails(LocalScraper.ID, id))

        val asked = ArrayList<String>()
        SeriesUpdates(db, repo) { asked += it.sourceId; emptyList() }.check()
        assertEquals(emptyList<String>(), asked)

        repo.toggleBookmark(repo.getMangaDetails(LocalScraper.ID, id))
        repo.removeOldTitles(System.currentTimeMillis() + 90L * 24 * 3600 * 1000)
        assertNotNull(db.mangaDao().getMangaById("local:$id"))
    }

    // ---- deleting -------------------------------------------------------------------------------

    @Test fun deletingABookFreesItAndKeepsTheRestOfTheSeries() = runBlocking {
        val repo = MangaRepository(db, AppPrefs(ctx), local = library())
        val (id, chapters) = imported(repo)
        val (second, first) = chapters
        repo.read(id, first, at = 10)
        repo.read(id, second, at = 20, percent = 40f)
        val gone = repo.local!!.book(second.id)!!.folder

        repo.local!!.deleteBook(second.id)

        assertFalse(gone.exists())
        assertEquals(listOf(first.id), repo.getChapterList(LocalScraper.ID, id).map { it.id })
        assertEquals("resumes from the book that stays", first.id, repo.getReadingHistoryOnce(LocalScraper.ID, id)!!.chapterId)
        assertEquals(listOf(first.id), db.historyDao().getChapterRows("local:$id").map { it.chapterId })

        repo.local!!.deleteBook(first.id)
        assertNull(db.mangaDao().getMangaById("local:$id"))
        assertNull(repo.getReadingHistoryOnce(LocalScraper.ID, id))
        assertEquals(emptyList<File>(), stored())
    }

    @Test fun deletingATitleRemovesEverythingOfIt() = runBlocking {
        val repo = MangaRepository(db, AppPrefs(ctx), local = library())
        val (id, chapters) = imported(repo)
        repo.read(id, chapters.last(), at = 10)
        repo.toggleBookmark(repo.getMangaDetails(LocalScraper.ID, id))

        repo.local!!.deleteTitle(id)

        assertEquals(emptyList<File>(), stored())
        assertNull(db.mangaDao().getMangaById("local:$id"))
        assertEquals(emptyList<Any>(), db.historyDao().getAllHistory())
        assertEquals(emptyList<Any>(), db.historyDao().getAllChapterProgress())
        assertEquals(emptyList<Any>(), db.bookmarkDao().getAllBookmarks())
    }
}

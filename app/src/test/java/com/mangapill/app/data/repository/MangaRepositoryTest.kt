package com.mangapill.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.ErrorReporter
import com.mangapill.app.data.download.ChapterDownloads
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.model.SearchFilters
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.scraper.MangaDexScraper
import com.mangapill.app.data.scraper.BaseScraper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The repository on a real database, with personal servers on localhost as its sources. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class MangaRepositoryTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = AppPrefs(ctx)
    private val repo = MangaRepository(db, prefs)
    private val http = MockWebServer().apply { start() }
    private val base = "http://localhost:${http.port}"
    /** Path -> body; anything else is a 404. */
    private val site = HashMap<String, String>()
    private val asked = ArrayList<String>()

    init {
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(asked) {
                asked += request.path!!
                site[request.path!!]?.let { MockResponse().setHeader("Content-Type", "application/atom+xml").setBody(it) } ?: MockResponse().setResponseCode(404)
            }
        }
    }

    @After fun close() { prefs.opdsServers.value.forEach { prefs.removeOpdsServer(it.id) }; http.shutdown(); db.close() }

    private fun manga(source: String, id: String, title: String) =
        Manga(id, title, "", "http://c/x.jpg", "Long synopsis", genres = listOf("Fantasy"), sourceId = source)

    private suspend fun seed(m: Manga, seen: Long = System.currentTimeMillis()) = db.mangaDao().insertManga(
        MangaEntity(m.key, m.title, "", m.coverImage, m.synopsis, "COMPLETED", 8f, m.genres.joinToString(","), m.sourceId, 12f, seen)
    )

    private fun feed(vararg entries: String) = """<feed xmlns="http://www.w3.org/2005/Atom"><title>Root</title>${entries.joinToString("")}</feed>"""
    private fun series(id: String, title: String) = """<entry><id>$id</id><title>$title</title><link rel="subsection" type="application/atom+xml" href="$id"/></entry>"""
    private fun book(id: String) = """<entry><id>$id</id><title>$id</title><link rel="http://vaemendis.net/opds-pse/stream" type="image/jpeg" href="/pages/$id/{pageNumber}" pse:count="2"/></entry>"""
    private fun addServer(id: String) = OpdsServer(id, id, "$base/$id/").also(prefs::saveOpdsServer)

    @Test fun aWriteThatFailsIsReportedNotSwallowed() = runBlocking {
        db.openHelper.writableDatabase.execSQL("DROP TABLE bookmarks")
        repo.clearLibrary()
        assertTrue(ErrorReporter.recentProblems().any { it.kind == "library" })
    }

    @Test fun aSearchCarriesOnThroughTheNextPagesAndEnds() = runBlocking {
        val server = addServer("p")
        val next = """<link rel="next" type="application/atom+xml" href="/p/s2"/>"""
        site["/p/"] = feed("""<link rel="search" type="application/atom+xml" href="$base/p/s?q={searchTerms}"/>""")
        site["/p/s?q=blade"] = feed(next, series("/s/1", "Blade One"))
        site["/p/s2"] = feed(series("/s/2", "Blade Two"), series("/s/3", "Blade One"))
        val filters = SearchFilters(query = "blade")
        val first = repo.searchStream(filters, server.sourceId).last()
        assertEquals(listOf("Blade One"), first.items.map { it.title })
        assertEquals(listOf(server.sourceId), first.answered)

        val second = repo.searchMore(filters, mapOf(server.sourceId to 2))
        assertEquals(listOf("Blade One", "Blade Two"), appendResults(first.items, second.bySource.values.toList()).map { it.title })
        assertEquals(emptyList<Manga>(), repo.searchMore(filters, mapOf(server.sourceId to 3)).bySource.getValue(server.sourceId))
    }

    @Test fun aFailedPageSaysSoAndKeepsItsPlace() = runBlocking {
        val server = addServer("q")
        site["/q/"] = feed("""<link rel="search" type="application/atom+xml" href="$base/q/s?q={searchTerms}"/>""")
        val more = repo.searchMore(SearchFilters(query = "gone"), mapOf(server.sourceId to 2))
        assertTrue(more.bySource.isEmpty())
        assertEquals(1, more.failures.size)
    }

    @Test fun browsingKeepsWhatIsAlreadyKnownAboutATitle() = runBlocking {
        val server = addServer("a")
        site["/a/"] = feed(series("/s/1", "Berserk"))
        val x = manga(server.sourceId, "s:$base/s/1", "Berserk"); seed(x)
        assertEquals(1, repo.trendingStream(server.sourceId, force = true).last().items.size)
        val row = db.mangaDao().getMangaById(x.key)!!
        assertEquals(listOf("Fantasy", "Long synopsis", "http://c/x.jpg", "COMPLETED"), listOf(row.genresCsv, row.synopsis, row.coverImage, row.status))
        assertEquals(8f, row.rating)
    }

    @Test fun removingASeriesRemovesEveryCopyTheListShowsAsOne() = runBlocking {
        val a = manga("mangadex", "1", "Berserk"); val b = manga("mangapill", "2", "Berserk (Official)"); val c = manga("mangapill", "3", "Vagabond")
        listOf(a, b, c).forEach { seed(it); repo.saveReadingHistory(it.sourceId, ReadingHistory(it.id, "c", 1f)); repo.toggleBookmark(it) }
        repo.removeFromHistory(repo.historyEntries().first().first { it.manga.title.startsWith("Berserk") }.manga)
        assertEquals(listOf("Vagabond"), repo.historyEntries().first().map { it.manga.title })
        repo.toggleBookmark(a)
        assertEquals(listOf("Vagabond"), repo.bookmarkedManga().first().map { it.title })
    }

    @Test fun theWidgetHearsAboutClearedAndRemovedHistory() = runBlocking {
        var calls = 0; repo.onHistoryChanged = { calls++ }
        repo.clearHistory(); assertEquals(1, calls)
        repo.removeFromHistory(manga("mangadex", "1", "X")); assertEquals(2, calls)
    }

    @Test fun aNewlyFollowedSeriesIsMarkedWhenTheListIsFull() {
        prefs.setChapterMarks((1..200).associate { "k$it" to 1f }); prefs.setChapterMarks(prefs.chapterMarks() + ("new" to 5f))
        assertTrue("new" in prefs.chapterMarks() && "k1" !in prefs.chapterMarks())
        assertEquals(200, prefs.chapterMarks().size)
    }

    @Test fun aSwitchedOffSourceIsNotUsedAnywhere() = runBlocking {
        prefs.setRemoteDisabledSources(setOf("mangapill", "mangadex"))
        try {
            val find = MangaRepository::class.java.getDeclaredMethod("mirrorCandidates", String::class.java).apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") val ids = (find.invoke(repo, "comick") as List<BaseScraper>).map { it.sourceId }
            assertFalse("$ids", "mangapill" in ids || "mangadex" in ids)
            val error = runCatching { repo.homeRail(HomeRail.POPULAR, force = true) }.exceptionOrNull()
            assertEquals("MangaDex is not available", error?.message)
        } finally { prefs.setRemoteDisabledSources(emptySet()) }
    }

    @Test fun offlineEachHomeRowShowsItsOwnTitlesOrNone() = runBlocking {
        seed(manga("mangapill", "9", "Some horror manga"))
        val romance = manga("mangadex", "7", "A love story").copy(rating = 7.5f)
        prefs.saveRail(HomeRail.ROMANCE.name, encodeRail(listOf(romance)))
        prefs.setRemoteDisabledSources(setOf("mangadex")) // stands in for being offline
        try {
            assertEquals(listOf(romance), repo.homeRail(HomeRail.ROMANCE))
            assertNotNull(runCatching { repo.homeRail(HomeRail.MANHWA) }.exceptionOrNull())
        } finally { prefs.setRemoteDisabledSources(emptySet()) }
        assertEquals(emptyList<Manga>(), decodeRail("not json"))
    }

    @Test fun aBorrowedChapterOpensOnAThirdSourceWhenItsOwnIsDown() = runBlocking {
        prefs.setRemoteDisabledSources(setOf("mangapill", "mangadex", "asurascans", "flamecomics", "manhuaplus", "comick"))
        try {
            // Its own source is a local server too: a real one could answer with another title.
            val own = addServer("own"); addServer("down"); addServer("up")
            site["/up/"] = feed("""<link rel="search" type="application/atom+xml" href="/up/find?q={searchTerms}"/>""", series("/s/1", "Berserk"))
            site["/up/find?q=Berserk"] = feed(series("/s/1", "Berserk"))
            site["/s/1"] = feed(book("b1"), book("b2"))
            val title = manga(own.sourceId, "s:$base/own/gone", "Berserk"); seed(title)
            val pages = repo.loadChapter(title.sourceId, title.id, "m|opds-down|m:$base/gone", 2f)
            assertEquals("up", pages.servedBy)
            assertEquals("$base/pages/b2/0", pages.pages.first().imageUrl)
        } finally { prefs.setRemoteDisabledSources(emptySet()) }
    }

    @Test fun nothingFoundIsAskedAgainNextTime() = runBlocking {
        val server = addServer("a")
        site["/a/"] = feed()
        assertTrue(repo.trendingStream(server.sourceId).last().items.isEmpty())
        prefs.removeOpdsServer("a"); prefs.saveOpdsServer(server) // forget the server's own copy of its root
        site["/a/"] = feed(series("/s/1", "Berserk"))
        assertEquals(1, repo.trendingStream(server.sourceId).last().items.size)
    }

    @Test fun pageAddressesAreAskedAgainOnlyWhenForced() = runBlocking {
        val server = addServer("a")
        site["/m/1"] = """{"readingOrder":[{"href":"/p/1.jpg"}]}"""
        suspend fun load(force: Boolean) = repo.loadChapter(server.sourceId, "s:$base/s/1", "m:$base/m/1", 1f, force).pages.single().imageUrl
        assertEquals("$base/p/1.jpg", load(false))
        site["/m/1"] = """{"readingOrder":[{"href":"/p/new.jpg"}]}"""
        assertEquals("$base/p/1.jpg", load(false))
        assertEquals("$base/p/new.jpg", load(true))
        assertTrue("under MangaDex's 15 minutes", MangaDexScraper().pageUrlTtlMs < 15 * 60_000L)
    }

    @Test fun oldTitlesNobodyFollowsAreRemovedOnceADay() = runBlocking {
        val root = File(ctx.cacheDir, "dl").apply { deleteRecursively(); mkdirs() }
        val downloads = ChapterDownloads(root)
        val repo = MangaRepository(db, prefs, downloads)
        val old = System.currentTimeMillis() - 40L * 24 * 3600 * 1000
        val names = listOf("read", "saved", "downloaded", "passed", "recent").associateWith { manga("mangadex", it, it) }
        names.values.forEach { seed(it, if (it.id == "recent") System.currentTimeMillis() else old) }
        db.historyDao().upsertHistory(com.mangapill.app.data.local.ReadingHistoryEntity("mangadex:read", "c", 1f, 1, 0f, 1))
        db.bookmarkDao().upsertBookmark(com.mangapill.app.data.local.BookmarkEntity("mangadex:saved", "READING", 1))
        File(root, downloads.keyOf("mangadex", "downloaded", "c").substringBefore('/')).apply { mkdirs() }.resolve("chapters.json")
            .writeText("""[{"id":"c","mangaId":"downloaded","number":1}]""")
        repo.removeOldTitles()
        for (n in names.keys) assertEquals(n, n != "passed", db.mangaDao().getMangaById("mangadex:$n") != null)
        seed(names.getValue("passed"), old); repo.removeOldTitles()
        assertNotNull("not twice on one day", db.mangaDao().getMangaById("mangadex:passed"))
        assertNull(prefs.savedRail("none"))
    }
}

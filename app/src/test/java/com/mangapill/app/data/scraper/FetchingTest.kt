package com.mangapill.app.data.scraper

import com.mangapill.app.data.ErrorText
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.model.SearchFilters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONArray
import org.jsoup.Jsoup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class FetchingTest {
    private val http = MockWebServer().apply { start() }
    @After fun stop() = http.shutdown()

    private inner class Site : BaseScraper() {
        override val sourceId = "site"
        override val sourceName = "Site"
        override val baseUrl = "http://localhost:${http.port}"
        override val minDelayBetweenRequestsMs = 0L
        override suspend fun search(filters: SearchFilters): List<Manga> = emptyList()
        override suspend fun getPopular(): List<Manga> = emptyList()
        override suspend fun getLatestUpdates(): List<Manga> = emptyList()
        override suspend fun getMangaDetails(sourceMangaId: String) = Manga(sourceMangaId, fetchTitlePage("/$sourceMangaId").text(), "", "")
        override suspend fun getChapterList(sourceMangaId: String) = listOf(Chapter(fetchTitlePage("/$sourceMangaId").text(), "", 1f))
        override suspend fun getChapterPages(sourceChapterId: String): List<PageImage> = emptyList()
        suspend fun text() = fetchText("/x")
    }

    @Test fun aBusySourceIsAskedAgainAfterThePauseItWants() {
        http.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))
        http.enqueue(MockResponse().setBody("ok"))
        val started = System.nanoTime()
        assertEquals("ok", runBlocking { Site().text() })
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 950)
    }

    @Test fun aLongPauseFailsAtOnceAndHoldsForTheNextRequest() {
        http.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
        val site = Site()
        repeat(2) {
            val e = assertThrows(ScraperException::class.java) { runBlocking { site.text() } }
            assertEquals("The source is busy. Wait a minute and try again.", ErrorText.describe(e))
        }
        assertEquals("the second one was not even sent", 1, http.requestCount)
    }

    @Test fun retryAfterIsReadAsSecondsOrADate() {
        assertEquals(5_000L, BaseScraper.retryAfterMs("5", 0))
        assertEquals(30_000L, BaseScraper.retryAfterMs("Wed, 21 Oct 2015 07:28:30 GMT", 1445412480_000))
        assertEquals("never longer than ten minutes", 600_000L, BaseScraper.retryAfterMs("99999", 0))
        assertNull(BaseScraper.retryAfterMs("soon", 0))
        assertNull(BaseScraper.retryAfterMs(null, 0))
    }

    @Test fun detailsAndChaptersShareOneDownload() = runBlocking {
        http.enqueue(MockResponse().setBody("<p>page</p>").setBodyDelay(200, java.util.concurrent.TimeUnit.MILLISECONDS))
        val site = Site()
        val details = async { site.getMangaDetails("t") }
        val chapters = async { site.getChapterList("t") }
        assertEquals("page", details.await().title)
        assertEquals("page", chapters.await().single().id)
        assertEquals(1, http.requestCount)
    }

    @Test fun anOversizedAnswerIsRefusedAndNotAskedForAgain() {
        val huge = Buffer().write(ByteArray(BaseScraper.MAX_BODY_BYTES.toInt() + 1))
        http.enqueue(MockResponse().setChunkedBody(huge, 64 * 1024))
        val e = assertThrows(ScraperException::class.java) { runBlocking { Site().text() } }
        assertTrue(e.message.orEmpty().contains("too large"))
        assertEquals(1, http.requestCount)
    }

    @Test fun cancellingStopsABodyStillArriving() = runBlocking {
        http.enqueue(MockResponse().setBody("x".repeat(2_000)).throttleBody(10, 100, TimeUnit.MILLISECONDS))
        val reading = launch(Dispatchers.IO) { Site().text() }
        delay(500)
        val started = System.nanoTime()
        reading.cancelAndJoin()
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    @Test fun technicalErrorsAreNotShownAsTheyAre() {
        val raw = ScraperException("Unexpected response code for CONNECT: 403", java.io.IOException("Unexpected response code for CONNECT: 403"))
        assertEquals("Couldn't reach the source. Check your connection and try again.", ErrorText.describe(raw))
        assertEquals("K did not return an OPDS feed", ErrorText.describe(ScraperException("K did not return an OPDS feed", IllegalArgumentException("x"), readable = true)))
    }

    @Test fun theNumberAfterChapterCountsNotTheSeason() {
        val rows = Jsoup.parse("""<ul>
            <li class="wp-manga-chapter"><a href="https://manhuaplus.com/manga/x/s2-chapter-15/">Season 2 Chapter 15</a></li>
            <li class="wp-manga-chapter"><a href="https://manhuaplus.com/manga/x/vol-3-chapter-21/">Vol.3 Chapter 21</a></li>
            <li class="wp-manga-chapter"><a href="https://manhuaplus.com/manga/x/ch-7/">S2 Ch. 7.5</a></li>
            <li class="wp-manga-chapter"><a href="https://manhuaplus.com/manga/x/chapter-9/">Season 2</a></li>
            <li class="wp-manga-chapter"><a href="https://manhuaplus.com/manga/x/3/">3</a></li></ul>""", "https://manhuaplus.com").select("li")
        assertEquals(listOf(21f, 15f, 9f, 7.5f, 3f), ManhuaPlusScraper().parseChapters("x", rows).map { it.chapterNumber })
    }

    // ---- MangaDex: the same number in several volumes ----------------------------------------------
    private val dex = MangaDexScraper()
    private fun feed(vararg rows: Triple<String, String?, String?>) = dex.parseFeed("m", JSONArray(rows.joinToString(",", "[", "]") { (id, vol, ch) ->
        """{"id":"$id","attributes":{"pages":5,"volume":${vol?.let { "\"$it\"" }},"chapter":${ch?.let { "\"$it\"" }}}}"""
    }))

    @Test fun numberingThatRestartsKeepsEveryVolumesChapters() {
        val rows = feed(Triple("a", "1", "2"), Triple("b", "2", "2"), Triple("c", "1", "1"), Triple("d", "2", "1"), Triple("e", "2", "1"), Triple("f", null, "1"), Triple("g", null, "9"))
        assertTrue(dex.sameNumberInSeveralVolumes(rows))
        val list = dex.oneChapterPerNumber(rows, restarts = true)
        assertEquals(listOf("g", "b", "d", "a", "c"), list.map { it.id })
        assertEquals("Vol. 2", list[1].title)
    }

    @Test fun groupsThatDisagreeAboutTheVolumeDoNotDoubleAChapter() {
        val rows = feed(Triple("a", "1", "2"), Triple("b", "2", "2"), Triple("c", null, null))
        assertEquals(listOf("a", "c"), dex.oneChapterPerNumber(rows, restarts = false).map { it.id })
        assertTrue(!dex.sameNumberInSeveralVolumes(feed(Triple("a", "1", "2"), Triple("b", null, "2"), Triple("c", "1", "2"))))
    }
}

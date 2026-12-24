package com.mangapill.app.data.scraper

import com.mangapill.app.data.model.SearchFilters
import com.mangapill.app.data.opds.OpdsServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Feeds that run over several pages or folders. */
class OpdsScraperTest {
    private val feeds = HashMap<String, String>()
    private val http = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = feeds[request.path]
                ?.let { MockResponse().setBody("""<feed xmlns="http://www.w3.org/2005/Atom"><title>T</title>$it</feed>""") }
                ?: MockResponse().setResponseCode(404)
        }
        start()
    }
    private val opds = OpdsScraper(OpdsServer("t", "Test", "http://localhost:${http.port}/"))

    @After fun stop() = http.shutdown()

    private fun link(rel: String, href: String) = """<link rel="$rel" type="application/atom+xml" href="$href"/>"""

    private fun series(id: String) = """<entry><id>$id</id><title>$id</title>${link("subsection", "/s/$id")}</entry>"""

    private fun book(id: String) = """<entry><id>$id</id><title>$id</title>""" +
        """<link rel="http://vaemendis.net/opds-pse/stream" type="image/jpeg" href="/p/$id/{pageNumber}" count="3"/></entry>"""

    private fun titles(page: Int) = runBlocking { opds.searchPage(SearchFilters(), page).map { it.title } }

    private fun chapters(path: String) =
        runBlocking { opds.getChapterList("s:http://localhost:${http.port}$path").map { it.title } }

    @Test fun thePopularListGoesOnPastItsFirstPage() {
        feeds["/"] = link("http://opds-spec.org/sort/popular", "/pop")
        feeds["/pop"] = link("next", "/pop2") + series("one")
        feeds["/pop2"] = series("two")
        assertEquals(listOf("one"), titles(1))
        assertEquals(listOf("two"), titles(2))
        assertEquals(emptyList<String>(), titles(3))
    }

    @Test fun aRootThatListsTheTitlesItselfGoesOnToo() {
        feeds["/"] = link("next", "/more") + series("one")
        feeds["/more"] = series("two")
        assertEquals(listOf("one"), titles(1))
        assertEquals(listOf("two"), titles(2))
    }

    @Test fun aLongSeriesIsListedWhole() {
        for (i in 1..60) feeds["/b$i"] = book("book$i") + if (i < 60) link("next", "/b${i + 1}") else ""
        assertEquals(60, chapters("/b1").size)
    }

    @Test fun everyFolderOfATitleIsLookedInto() {
        feeds["/v"] = (1..45).joinToString("") { series("$it") }
        for (i in 1..45) feeds["/s/$i"] = book("book$i")
        assertEquals(45, chapters("/v").size)
    }

    @Test fun aNextLinkThatLoopsIsFollowedOnce() {
        feeds["/a"] = link("next", "/b") + book("one")
        feeds["/b"] = link("next", "/a") + book("two")
        assertEquals(listOf("two", "one"), chapters("/a"))
        assertEquals(2, http.requestCount)
    }
}

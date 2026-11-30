package com.mangapill.app.data

import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.scraper.MangaDexScraper
import com.mangapill.app.data.scraper.OpdsScraper
import com.mangapill.app.data.scraper.ScraperException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Input the app does not control (site JSON, ids from other devices, typed URLs) fails cleanly. */
class MalformedInputTest {
    @Test fun oneBrokenMangaDexEntryDoesNotLoseTheList() {
        val json = JSONObject(
            """{"data":[
                {"id":"a","attributes":{"title":{"en":"Alpha"},"tags":[]},"relationships":[]},
                {"id":"b"},
                "not an object",
                {"id":"a","attributes":{"title":{"en":"Alpha again"},"tags":[]},"relationships":[]},
                {"id":"c","attributes":{"title":{"en":"Gamma"},"tags":[]},"relationships":[]}
            ]}"""
        )
        val list = MangaDexScraper().parseMangaList(json)
        assertEquals(listOf("a", "c"), list.map { it.id })
    }

    private val opds = OpdsScraper(OpdsServer(id = "t", name = "Test", url = "http://example.invalid/opds"))

    @Test fun aDamagedStreamedChapterIdFailsInsteadOfCrashing() {
        for (id in listOf("p:abc:http://x/{pageNumber}", "p:-1:http://x/{pageNumber}", "p:99999999:http://x/{pageNumber}")) {
            assertThrows(ScraperException::class.java) { runBlocking { opds.getChapterPages(id) } }
        }
        assertEquals(3, runBlocking { opds.getChapterPages("p:3:http://x/{pageNumber}") }.size)
    }

    @Test fun aMalformedAddressIsAScraperErrorNotAnIllegalArgument() {
        assertThrows(ScraperException::class.java) { runBlocking { opds.getChapterPages("m:http://bad host/manifest") } }
    }
}

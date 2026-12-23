package com.mangapill.app.data

import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.opds.PersonalUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalUrlsTest {
    private val kavita = "http://192.168.1.5:5000/api/opds/1f0c7a52-9d7e-4a53-8f7d-2f3d5a6b7c8d"

    @Test fun aKeyInThePathIsHiddenAndComesBackOnlyWithTheServersAddress() {
        for (id in listOf("s:$kavita/series/3", "p:20:$kavita/image?seriesId=3&pageNumber={pageNumber}", "b:m:$kavita/x")) {
            val hidden = PersonalUrls.conceal(id)
            assertFalse(hidden, "1f0c7a52" in hidden || "192.168" in hidden)
            assertEquals("unchanged the second time", hidden, PersonalUrls.conceal(hidden))
            assertEquals(id, PersonalUrls.reveal(hidden, kavita))
            assertNull(PersonalUrls.reveal(hidden, "http://192.168.1.5:5000/api/opds/another-key-0000"))
        }
    }

    @Test fun serversWithoutAKeyInThePathRoundTrip() {
        for ((root, path) in listOf(
            "http://nas:25600/opds/v1.2/catalog" to "http://nas:25600/opds/v1.2/series/0B9XYZ12345AB",
            "http://h:4567/api/opds/v1.2" to "http://h:4567/api/opds/v1.2/manga/12/chapters",
            "https://me:pw@comics.example.com/opds/" to "https://me:pw@comics.example.com/opds/books/a",
            "http://h/stump_ab12cd34_efgh5678/opds/v1.2/catalog" to "http://h/stump_ab12cd34_efgh5678/opds/v1.2/series/6f9619ff-8b86-d011-b42d-00cf4fc964ff",
            "http://h/feed?apiKey=abc123" to "http://h/feed/9?apiKey=abc123"
        )) {
            val hidden = PersonalUrls.conceal("s:$path")
            assertTrue(hidden, hidden.startsWith("s:{server}/") && listOf("pw@", "stump_", "abc123").none { it in hidden })
            assertEquals("s:$path", PersonalUrls.reveal(hidden, root))
        }
    }

    @Test fun reportsNameOnlyTheHostOfAPersonalServer() {
        fun report(text: String) = PersonalUrls.forReport(text, setOf("comics.example.com"))
        assertEquals("failed: http://192.168.1.5 x", report("failed: $kavita/series/3 x"))
        assertEquals("https://comics.example.com", report("https://me:pw@comics.example.com:8443/some/path?k=1"))
        assertEquals("http://nas", report("http://nas:25600/opds/v1.2/series/1"))
        assertEquals("https://api.mangadex.org/manga/1", report("https://api.mangadex.org/manga/1?x=1#y"))
        // A public address is kept for finding the fault, without a key even when the server is unknown.
        assertEquals("https://kavita.example.org/api/opds/[removed]/series/3", report("https://kavita.example.org/api/opds/abcdefgh/series/3"))
        assertEquals("https://site.org/a", report("https://user:secret@site.org/a"))
    }

    @Test fun aServerWithANewKeyStillOpensItsOldIds() {
        val old = "http://h:5000/api/opds/oldkey12"
        val server = OpdsServer("a", "K", "http://h:5000/api/opds/newkey34", idUrl = old)
        assertEquals("$old/series/3", server.toId("http://h:5000/api/opds/newkey34/series/3"))
        assertEquals("http://h:5000/api/opds/newkey34/series/3", server.fromId("$old/series/3"))
        assertEquals("http://cdn/x", server.toId("http://cdn/x"))
        assertTrue(server.copy(url = old).sameCatalog(server.url))
        assertFalse(server.sameCatalog("http://other:5000/api/opds/newkey34"))
        assertFalse(server.sameCatalog("http://h:5000/opds/v1.2/catalog"))
    }

    @Test fun oneDamagedServerEntryKeepsTheOthers() =
        assertEquals(listOf("a"), OpdsServer.listFromJson("""[{"id":"a","name":"n","url":"http://h"},{"name":"broken"},7]""").map { it.id })
}

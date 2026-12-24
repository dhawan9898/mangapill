package com.mangapill.app.data.download

import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.scraper.OwnServerCalls
import com.mangapill.app.data.scraper.SourceRegistry
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ChapterDownloadsTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5, 6, 7, 8)
    private val ch = Chapter("c", "m", 1f)
    private val pages = (1..3).map { PageImage(it, "https://img.test/$it.jpg") }

    private fun tmp() = File.createTempFile("dls", "").let { it.delete(); it.mkdirs(); it }

    /** A site that answers every page with [body] (a picture unless said otherwise). */
    private fun site(type: String = "image/jpeg", body: (url: String) -> ByteArray = { jpeg }) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val bytes = body(chain.request().url.toString())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body(bytes.toResponseBody(type.toMediaType())).build()
        }.build()

    private fun wait(ms: Long = 8000, done: () -> Boolean) {
        val start = System.currentTimeMillis()
        while (!done() && System.currentTimeMillis() - start < ms) Thread.sleep(10)
        assertTrue("timed out", done())
    }

    private fun ChapterDownloads.state(chapter: String = "c") = states.value[keyOf("s", "m", chapter)]

    private fun ChapterDownloads.start(chapter: Chapter = ch) = download("s", "m", chapter, listOf(ch)) { pages }

    @Test fun aWholeChapterIsSaved() {
        val root = tmp()
        val d = ChapterDownloads(root, site())
        d.start()
        wait { d.state() == DownloadState.Done }
        assertEquals("3", File(root, "${d.keyOf("s", "m", "c")}/pages").readText())
        assertEquals(3L * jpeg.size + 1, d.sizeBytes())
    }

    @Test fun aBlockPageIsNotSavedAsAPicture() {
        val d = ChapterDownloads(tmp(), site("text/html") { "<html>Just a moment</html>".toByteArray() })
        d.start()
        wait { d.state() is DownloadState.Failed }
        assertEquals(0L, d.sizeBytes())
    }

    @Test fun leftoversWithNoQueueEntryAreCleared() {
        val root = tmp()
        File(root, "aa/bb").mkdirs()
        File(root, "aa/bb/0001").writeBytes(ByteArray(5000))
        val d = ChapterDownloads(root, site())
        wait { !File(root, "aa").exists() }
        assertEquals(0L, d.sizeBytes())
    }

    @Test fun chaptersFromEarlierVersionsStayDownloaded() {
        val root = tmp()
        val key = ChapterDownloads(tmp()).keyOf("mangadex", "m1", "c1")
        File(root, key).mkdirs()
        File(root, "$key/0001").writeBytes(jpeg)
        File(root, "$key/pages").writeText("1")
        File(root, "${key.substringBefore('/')}/chapters.json")
            .writeText(ChapterDownloads.encodeChapters(listOf(Chapter("c1", "m1", 7f))))
        val d = ChapterDownloads(root, site())
        wait { d.states.value[key] == DownloadState.Done }
        // The folder name is only a hash: the source is recovered from the saved chapter list.
        val title = d.titles(emptyList(), listOf("mangapill", "mangadex")).single()
        assertEquals("mangadex" to "m1", title.sourceId to title.mangaId)
        assertEquals(7f, title.chapters.single().chapter!!.chapterNumber)
    }

    @Test fun stopThenDownloadAgainAtOnceFinishes() {
        val calls = AtomicInteger()
        val d = ChapterDownloads(tmp(), site {
            if (calls.getAndIncrement() == 0) Thread.sleep(700)
            jpeg
        })
        d.start()
        Thread.sleep(200)
        d.remove("s", "m", "c")
        d.start()
        wait { d.state() == DownloadState.Done }
        Thread.sleep(300)
        assertEquals(DownloadState.Done, d.state())
        assertEquals(3, d.localFiles())
    }

    private fun ChapterDownloads.localFiles() = titles(emptyList(), emptyList()).single().chapters.single().bytes.let { ((it - 1) / jpeg.size).toInt() }

    @Test fun aQueueSavedBeforeTheAppClosedCarriesOnWithoutRefetching() {
        val root = tmp()
        val fetched = java.util.Collections.synchronizedList(ArrayList<String>())
        var failThird = true
        val client = site { url ->
            if (failThird && url.endsWith("/3.jpg")) throw IOException("no signal")
            fetched.add(url.substringAfterLast('/'))
            jpeg
        }
        // Offline: the failure leaves the chapter queued rather than failed.
        val first = ChapterDownloads(root, client, online = { false })
        first.start()
        wait { fetched.size == 2 && first.state() == DownloadState.Queued }

        failThird = false
        fetched.clear()
        val second = ChapterDownloads(root, client, onQueued = {})
        second.loader = { _, _, _ -> pages }
        kotlinx.coroutines.runBlocking { second.runQueue() }
        assertEquals(DownloadState.Done, second.state())
        assertEquals(listOf("3.jpg"), fetched.toList())
    }

    @Test fun aFailedChapterCanBeRetried() {
        var broken = true
        val d = ChapterDownloads(tmp(), site { if (broken) "<html>".toByteArray() else jpeg })
        d.start()
        wait { d.state() is DownloadState.Failed }
        broken = false
        d.retryFailed()
        wait { d.state() == DownloadState.Done }
    }

    @Test fun nothingRunsWhileTheConnectionIsNotAllowed() {
        var wifi = false
        val d = ChapterDownloads(tmp(), site(), onQueued = {}, allowed = { wifi })
        d.start()
        kotlinx.coroutines.runBlocking { d.runQueue() }
        assertEquals(DownloadState.Queued, d.state())
        wifi = true
        kotlinx.coroutines.runBlocking { d.runQueue() }
        assertEquals(DownloadState.Done, d.state())
    }

    @Test fun stoppingTheWorkerLeavesTheChapterQueued() = kotlinx.coroutines.runBlocking {
        val d = ChapterDownloads(tmp(), site { Thread.sleep(400); jpeg }, onQueued = {})
        d.start()
        val run = launch(kotlinx.coroutines.Dispatchers.IO) { d.runQueue() }
        wait { d.state() is DownloadState.Running }
        run.cancel()
        run.join()
        assertEquals(DownloadState.Queued, d.state())
        assertEquals(1, d.pendingCount())
    }

    /** A chapter folder whose marker reads [marker], with only the pages in [present]. */
    private fun saved(root: File, marker: String, vararg present: String): File {
        val dir = File(root, ChapterDownloads(tmp()).keyOf("s", "m", "c"))
        dir.mkdirs()
        present.forEach { File(dir, it).writeBytes(jpeg) }
        File(dir, "pages").writeText(marker)
        return dir
    }

    @Test fun aChapterMissingPagesIsNotDownloadedAfterARestart() {
        val root = tmp()
        val dir = saved(root, "3", "0001")
        val d = ChapterDownloads(root, site())
        wait { !dir.exists() || d.state() != null }
        assertEquals(null, d.state())
        d.start()
        wait { d.state() == DownloadState.Done }
    }

    @Test fun aHalfWrittenMarkerLeavesTheChapterQueued() {
        val root = tmp()
        // The app closed while the chapter was being finished: its queue entry is still there.
        ChapterDownloads(root, site(), onQueued = {}).start()
        val queue = File(root, ".queue")
        wait { queue.listFiles().orEmpty().any { it.name.endsWith(".json") } }
        val dir = saved(root, "", "0001", "0002", "0003")
        val d = ChapterDownloads(root, site(), onQueued = {})
        d.loader = { _, _, _ -> pages }
        wait { d.state() != null }
        assertEquals(DownloadState.Queued, d.state())
        kotlinx.coroutines.runBlocking { d.runQueue() }
        assertEquals(DownloadState.Done, d.state())
        assertEquals("3", File(dir, "pages").readText())
    }

    @Test fun aChapterThatLostAPageCanBeDownloadedAgain() {
        val root = tmp()
        val d = ChapterDownloads(root, site())
        d.start()
        wait { d.state() == DownloadState.Done }
        val page = File(root, "${d.keyOf("s", "m", "c")}/0002")
        page.delete()
        d.start()
        wait { page.isFile && d.state() == DownloadState.Done }
    }

    @Test fun aSlowPageFromTheReadersOwnServerIsNotCutOff() {
        val http = MockWebServer()
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setBody(Buffer().write(jpeg)).setBodyDelay(700, TimeUnit.MILLISECONDS)
        }
        http.start()
        try {
            SourceRegistry.setOpdsServers(listOf(OpdsServer("t", "Home", http.url("/opds").toString())))
            val client = OkHttpClient.Builder().callTimeout(300, TimeUnit.MILLISECONDS).build()
            val d = ChapterDownloads(tmp(), client)
            d.download("s", "m", ch, listOf(ch)) { listOf(PageImage(1, http.url("/1.jpg").toString())) }
            wait { d.state() == DownloadState.Done || d.state() is DownloadState.Failed }
            assertEquals(DownloadState.Done, d.state())
        } finally {
            SourceRegistry.setOpdsServers(emptyList())
            http.shutdown()
        }
    }

    @Test fun onlyTheReadersOwnServersLoseTheTimeLimit() {
        try {
            SourceRegistry.setOpdsServers(listOf(OpdsServer("t", "Home", "http://home.test:8080/opds")))
            val calls = OwnServerCalls(OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build())
            fun limit(url: String) = calls.newCall(Request.Builder().url(url).build()).timeout().timeoutNanos()
            assertEquals(0L, limit("http://home.test:8080/page/1"))
            assertEquals(TimeUnit.SECONDS.toNanos(30), limit("http://home.test:9090/page/1"))
            assertEquals(TimeUnit.SECONDS.toNanos(30), limit("https://img.test/1.jpg"))
        } finally {
            SourceRegistry.setOpdsServers(emptyList())
        }
    }

    @Test fun removingEverythingLeavesNothingBehind() {
        val root = tmp()
        val d = ChapterDownloads(root, site())
        d.start()
        wait { d.state() == DownloadState.Done }
        d.removeAll()
        wait { !root.exists() }
        assertEquals(0L, d.sizeBytes())
        assertTrue(d.states.value.isEmpty())
    }
}

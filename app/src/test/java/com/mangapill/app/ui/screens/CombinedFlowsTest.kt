package com.mangapill.app.ui.screens

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.download.ChapterDownloads
import com.mangapill.app.data.download.DownloadState
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.screens.reader.DualModeReaderScreen
import com.mangapill.app.ui.theme.AppTheme
import com.mangapill.app.ui.theme.MangapillTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Where the download, progress, source and reader changes meet, against a local OPDS server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w393dp-h851dp-port-xhdpi", application = android.app.Application::class)
class CombinedFlowsTest {
    @get:Rule(order = 0) val closing = ClosesAfter { db.close() }
    @get:Rule(order = 1) val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = AppPrefs(ctx)
    private val root = File(ctx.cacheDir, "combined").apply { deleteRecursively(); mkdirs() }
    private val downloads = ChapterDownloads(root)
    private val repo = MangaRepository(db, prefs, downloads)
    private val http = MockWebServer()
    private val requested = CopyOnWriteArrayList<String>()

    /** Where the chapter's one page is now: servers hand out new addresses and drop the old ones. */
    @Volatile private var page = "/p/old.jpg"
    private lateinit var source: String
    private lateinit var manga: String
    private fun chapterId(n: Int) = "m:http://localhost:${http.port}/m/$n"

    @Before fun startServer() {
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requested += path
                return when {
                    path.startsWith("/m/") -> MockResponse().setBody("""{"readingOrder":[{"href":"$page"}]}""")
                    path == "/p/new.jpg" -> MockResponse().setBody(Buffer().write(JPEG))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        http.start()
        val server = OpdsServer("c${http.port}", "Test", "http://localhost:${http.port}/")
        prefs.saveOpdsServer(server)
        source = server.sourceId
        manga = "s:http://localhost:${http.port}/s"
        runBlocking { db.mangaDao().insertManga(MangaEntity("$source:$manga", "Iron Tide", "", "", "", "ONGOING", 7f, "", source, 0f)) }
    }

    @After fun stop() = http.shutdown()

    private fun waitFor(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun tapToRetryAsksForNewPageAddresses() {
        rule.setContent {
            MangapillTheme(theme = AppTheme.DARK, clearGlass = false) {
                DualModeReaderScreen(source, manga, chapterId(1), 1f, repo, {}, {})
            }
        }
        waitFor("Failed to load page 1. Tap to retry.")
        page = "/p/new.jpg"
        rule.onNodeWithText("Failed to load page 1. Tap to retry.").performClick()
        // Reading the screen lets Robolectric's main looper run, which the reload waits on.
        rule.waitUntil(15_000) { rule.onAllNodesWithText("Page 1 / 1").fetchSemanticsNodes(); "/p/new.jpg" in requested }
    }

    @Test fun aDownloadedChapterReadsOfflineAndKeepsItsOwnProgress() = runBlocking {
        page = "/p/new.jpg"
        val chapters = listOf(2, 1).map { Chapter(chapterId(it), manga, it.toFloat(), null, null, "") }
        repo.downloadChapter(source, manga, chapters[1], chapters)
        val key = downloads.keyOf(source, manga, chapterId(1))
        val deadline = System.currentTimeMillis() + 15_000
        while (downloads.states.value[key] != DownloadState.Done) {
            check(System.currentTimeMillis() < deadline) { "download: ${downloads.states.value[key]}" }
            Thread.sleep(20)
        }
        http.shutdown()

        assertEquals(1, repo.loadChapter(source, manga, chapterId(1), 1f, force = true).pages.size)
        assertEquals(2, repo.getChapterList(source, manga).size)
        repo.saveReadingHistory(source, ReadingHistory(manga, chapterId(1), 1f, 1, 100f))
        assertNotNull(repo.seriesProgress(source, manga).first().readIds(chapters).singleOrNull { it == chapterId(1) })
        // The next chapter to read is the one after, known from the saved list alone.
        assertEquals(chapterId(2), repo.chapterToRead(source, manga)?.id)
        // Old-title cleanup keeps what is downloaded, so the Downloads tab still has its name.
        repo.removeOldTitles(now = System.currentTimeMillis() + 400L * 24 * 3600 * 1000)
        assertEquals("Iron Tide", repo.downloadedTitles().single().second?.title)
    }

    private companion object {
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(64) { 1 }
    }
}

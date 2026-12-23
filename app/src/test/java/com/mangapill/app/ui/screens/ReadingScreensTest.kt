package com.mangapill.app.ui.screens

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.screens.details.MangaDetailsScreen
import com.mangapill.app.ui.screens.reader.DualModeReaderScreen
import com.mangapill.app.ui.theme.AppTheme
import com.mangapill.app.ui.theme.MangapillTheme
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The series page and the reader, against a local OPDS server that can be slow or fail. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w393dp-h851dp-port-xhdpi", application = android.app.Application::class)
class ReadingScreensTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = AppPrefs(ctx)
    private val repo = MangaRepository(db, prefs)
    private val http = MockWebServer()
    /** Counted down when the source answers. */
    private var answer = CountDownLatch(0)
    @Volatile private var feedFails = false

    private lateinit var source: String
    private lateinit var manga: String
    private fun chapterId(n: Int) = "p:3:http://localhost:${http.port}/pages/$n?page={pageNumber}"

    @Before fun startServer() {
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!request.path.orEmpty().startsWith("/s")) return MockResponse().setResponseCode(404)
                answer.await(20, TimeUnit.SECONDS)
                if (feedFails) return MockResponse().setResponseCode(404)
                val books = (1..CHAPTERS).joinToString("") {
                    """<entry><id>$it</id><title>Book $it</title><link rel="http://vaemendis.net/opds-pse/stream" type="image/jpeg" href="/pages/$it?page={pageNumber}" pse:count="3"/></entry>"""
                }
                return MockResponse().setHeader("Content-Type", "application/atom+xml")
                    .setBody("""<feed xmlns="http://www.w3.org/2005/Atom" xmlns:pse="http://vaemendis.net/opds-pse/ns"><title>Iron Tide</title>$books</feed>""")
            }
        }
        http.start()
        val server = OpdsServer("t${http.port}", "Test", "http://localhost:${http.port}/")
        prefs.saveOpdsServer(server)
        source = server.sourceId
        manga = "s:http://localhost:${http.port}/s"
        runBlocking { db.mangaDao().insertManga(MangaEntity("$source:$manga", "Iron Tide", "", "", "A saved synopsis", "ONGOING", 7f, "Action", source, 0f)) }
    }

    @After fun stop() { answer.countDown(); http.shutdown(); db.close() }

    private fun read(n: Int, page: Int, percent: Float) = runBlocking {
        repo.saveReadingHistory(source, ReadingHistory(manga, chapterId(n), n.toFloat(), page, percent))
    }

    private fun details(fontScale: Float = 1f, onChapter: (Chapter) -> Unit = {}) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MangapillTheme(theme = AppTheme.DARK, clearGlass = false) { MangaDetailsScreen(source, manga, repo, {}, onChapter) }
        }
    }

    private fun reader(n: Int) = rule.setContent {
        MangapillTheme(theme = AppTheme.DARK, clearGlass = false) {
            DualModeReaderScreen(source, manga, chapterId(n), n.toFloat(), repo, {}, {})
        }
    }

    private fun waitFor(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun savedTitleShowsWhileTheSourceIsSlow() {
        answer = CountDownLatch(1)
        read(12, 2, 60f)
        details()
        waitFor("A saved synopsis")
        rule.onNodeWithText("Loading…").assertIsDisplayed()
        answer.countDown()
        waitFor("Resume Ch. 12")
        rule.onNodeWithText("Chapters ($CHAPTERS)").assertExists()
    }

    @Test fun finishedChapterContinuesWithTheNext() {
        read(12, 3, 100f)
        var opened: Chapter? = null
        details { opened = it }
        waitFor("Continue with Ch. 13")
        android.os.SystemClock.setCurrentTimeMillis(60_000)
        rule.onNodeWithText("Continue with Ch. 13").performClick()
        rule.runOnIdle { assertEquals(13f, opened?.chapterNumber) }
    }

    @Test fun titleBarAppearsOnceTheCoverIsGone() {
        details()
        waitFor("Start reading")
        assertEquals(1, rule.onAllNodesWithText("Iron Tide").fetchSemanticsNodes().size)
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        rule.onNodeWithText("Iron Tide").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-xhdpi") fun mainButtonStaysOnOneLine() {
        read(12, 2, 60f)
        details(fontScale = 1.3f)
        waitFor("Resume Ch. 12")
        val layout = ArrayList<TextLayoutResult>()
        rule.onNodeWithText("Resume Ch. 12", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertEquals(1, layout.single().lineCount)
        assertFalse("The label is cut off", layout.single().isLineEllipsized(0))
    }

    @Test fun readingToTheEndFinishesTheChapterEvenWithAShortLastPage() {
        reader(CHAPTERS)
        waitFor("Page 1 / 3")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        waitFor("You're all caught up")
        waitFor("Page 3 / 3")
        rule.waitUntil(5_000) { runBlocking { repo.getReadingHistoryOnce(source, manga)?.scrollPercentage == 100f } }
    }

    @Test fun failedChapterListIsNotTheEndOfTheSeries() {
        feedFails = true
        reader(12)
        waitFor("Page 1 / 3")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        waitFor("Couldn't check for the next chapter")
        assertEquals(0, rule.onAllNodesWithText("You're all caught up").fetchSemanticsNodes().size)
        feedFails = false
        rule.onNodeWithText("Try again").performClick()
        waitFor("Next: Chapter 13  ›")
    }

    private companion object { const val CHAPTERS = 30 }
}

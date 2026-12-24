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
import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.ui.screens.reader.PageFit
import com.mangapill.app.ui.screens.reader.ReaderKeys
import com.mangapill.app.ui.screens.reader.ReaderPrefs
import androidx.compose.ui.test.onAllNodesWithContentDescription
import kotlinx.coroutines.flow.first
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
    @get:Rule(order = 0) val closing = ClosesAfter { db.close() }
    @get:Rule(order = 1) val rule = createComposeRule()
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

    @After fun stop() {
        answer.countDown()
        http.shutdown()
        ReaderPrefs.get(ctx).apply { setContinuous(true); setVolumeKeys(false); setPageFit(PageFit.SCREEN) }
        prefs.setReaderMode(ReaderMode.WEBTOON)
    }

    private fun read(n: Int, page: Int, percent: Float) = runBlocking {
        repo.saveReadingHistory(source, ReadingHistory(manga, chapterId(n), n.toFloat(), page, percent))
    }

    private fun details(fontScale: Float = 1f, onChapter: (Chapter) -> Unit = {}) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MangapillTheme(theme = AppTheme.DARK, clearGlass = false) { MangaDetailsScreen(source, manga, repo, {}, onChapter) }
        }
    }

    private fun reader(n: Int, onOpen: (Chapter) -> Unit = {}) = rule.setContent {
        MangapillTheme(theme = AppTheme.DARK, clearGlass = false) {
            DualModeReaderScreen(source, manga, chapterId(n), n.toFloat(), repo, {}, onOpen)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun landscapeShowsTwoPagesAndFinishesTheChapter() {
        prefs.setReaderMode(ReaderMode.MANGA_HORIZONTAL)
        read(12, 2, 60f)
        reader(12)
        // Page 1 stands alone, so page 2 comes with page 3: the end of this three-page chapter.
        waitFor("Page 2–3 / 3")
        // Both are on screen (this server has no pictures to give).
        waitFor("Failed to load page 2. Tap to retry.")
        waitFor("Failed to load page 3. Tap to retry.")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Page 2–3 / 3").fetchSemanticsNodes().isNotEmpty() &&
                runBlocking { repo.startPageOf(source, manga, chapterId(12)) } == 3
        }
    }

    @Test fun portraitShowsOnePage() {
        prefs.setReaderMode(ReaderMode.MANGA_HORIZONTAL)
        read(12, 2, 60f)
        reader(12)
        waitFor("Page 2 / 3")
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
        // The pages above grow as their images settle, which pushes this button under the reader's
        // bottom bar. Scroll to the end again, as a reader would, before tapping it.
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        rule.onNodeWithText("Try again").performClick()
        // The list is back, and the next chapter is added under this one.
        waitFor("End of chapter 12")
    }

    @Test fun readingOnIntoTheNextChapterSavesBothAndRetitlesTheReader() {
        reader(12)
        waitFor("Iron Tide")
        waitFor("Page 1 / 3")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        waitFor("End of chapter 12")
        // Items 0 to 2 are chapter 12's pages, 3 the heading, 4 the first page of chapter 13.
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        waitFor("Chapter 13")
        rule.waitUntil(5_000) { runBlocking { repo.getReadingHistoryOnce(source, manga)?.chapterNumber == 13f } }
        val read = runBlocking { repo.seriesProgress(source, manga).first() }
        assertEquals(true, read.chapters.first { it.chapterNumber == 12f }.finished)
    }

    @Test fun continuousReadingCanBeSwitchedOff() {
        ReaderPrefs.get(ctx).setContinuous(false)
        reader(12)
        waitFor("Page 1 / 3")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        waitFor("Next: Chapter 13  ›")
    }

    @Test fun chapterListInTheReaderOpensTheChosenChapter() {
        var opened: Chapter? = null
        reader(12) { opened = it }
        waitFor("Page 1 / 3")
        rule.onNodeWithContentDescription("Chapter list").performClick()
        waitFor("Reading now")
        rule.onNodeWithText("Chapter 14 · Book 14").performClick()
        rule.runOnIdle { assertEquals(14f, opened?.chapterNumber) }
    }

    @Test fun volumeKeysTurnPagesOnlyWhenAskedFor() {
        ReaderPrefs.get(ctx).setVolumeKeys(true)
        prefs.setReaderMode(ReaderMode.MANGA_HORIZONTAL)
        reader(12)
        waitFor("Page 1 / 3")
        val down = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
        rule.runOnIdle { assertEquals(true, ReaderKeys.handle(down)) }
        waitFor("Page 2 / 3")
        rule.onNodeWithContentDescription("Reader options").performClick()
        rule.runOnIdle { assertEquals("A panel is open", false, ReaderKeys.handle(down)) }
    }

    @Test fun aRecreatedReaderDoesNotFinishTheChapterItReadOnInto() {
        val restore = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restore.setContent {
            MangapillTheme(theme = AppTheme.DARK, clearGlass = false) {
                DualModeReaderScreen(source, manga, chapterId(12), 12f, repo, {}, {})
            }
        }
        waitFor("Page 1 / 3")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        waitFor("End of chapter 12")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        rule.waitUntil(5_000) { runBlocking { repo.getReadingHistoryOnce(source, manga)?.chapterNumber == 13f } }
        restore.emulateSavedInstanceStateRestore()
        waitFor("Page 1 / 3")
        waitFor("Chapter 13")
        val thirteen = runBlocking { repo.seriesProgress(source, manga).first() }.chapters.first { it.chapterNumber == 13f }
        assertEquals(false, thirteen.finished)
    }

    @Test fun readerOptionsOfferPageFitInPagedModeOnly() {
        prefs.setReaderMode(ReaderMode.MANGA_RTL)
        reader(12)
        waitFor("Page 1 / 3")
        rule.onNodeWithContentDescription("Reader options").performClick()
        rule.onNodeWithText("Fit width").performClick()
        rule.runOnIdle { assertEquals(PageFit.WIDTH, ReaderPrefs.get(ctx).pageFit.value) }
        assertEquals(0, rule.onAllNodesWithText("Carry on into the next chapter").fetchSemanticsNodes().size)
    }

    @Test fun aChapterIsMarkedReadFromItsMenu() {
        details()
        waitFor("Start reading")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        rule.onAllNodesWithContentDescription("Chapter options")[0].performClick()
        rule.onNodeWithText("Mark read up to here").performClick()
        rule.waitUntil(5_000) {
            runBlocking { repo.seriesProgress(source, manga).first().chapters.size == CHAPTERS }
        }
    }

    private companion object { const val CHAPTERS = 30 }
}

package com.mangapill.app.ui.screens.home

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The results grid asking for more: appending, ending, failing, and a new search in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class MoreResultsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = AppPrefs(ctx)
    private val repo = MangaRepository(db, prefs)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = MockWebServer()
    @Volatile private var secondPageFails = false
    private lateinit var state: HomeState

    private fun feed(body: String) = MockResponse().setHeader("Content-Type", "application/atom+xml")
        .setBody("""<feed xmlns="http://www.w3.org/2005/Atom"><title>Root</title>$body</feed>""")

    private fun series(id: String) = """<entry><id>$id</id><title>Blade $id</title><link rel="subsection" type="application/atom+xml" href="/s/$id"/></entry>"""

    init {
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/" -> feed("""<link rel="search" type="application/atom+xml" href="/find?q={searchTerms}"/>""")
                "/find?q=blade" -> feed("""<link rel="next" type="application/atom+xml" href="/two"/>""" + series("1"))
                "/two" -> if (secondPageFails) MockResponse().setResponseCode(404) else feed(series("2"))
                "/find?q=other" -> feed(series("9"))
                else -> MockResponse().setResponseCode(404)
            }
        }
        http.start()
        val server = OpdsServer("m${http.port}", "Test", "http://localhost:${http.port}/")
        prefs.saveOpdsServer(server)
        state = HomeState(repo, scope).apply { selectSource(server.sourceId) }
    }

    @After fun close() {
        scope.cancel()
        prefs.opdsServers.value.forEach { prefs.removeOpdsServer(it.id) }
        http.shutdown()
        db.close()
    }

    private fun await(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "timed out" }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(10)
        }
    }

    private fun search(text: String) {
        state.searchFor(text)
        await { !state.searchPending }
    }

    private fun more() {
        state.loadMore()
        await { !state.loadingMore }
    }

    private val titles get() = state.results.map { it.title }

    @Test fun appendsUntilNothingNewComes() {
        search("blade")
        assertTrue(state.canLoadMore)
        more()
        assertEquals(listOf("Blade 1", "Blade 2"), titles)
        more()
        assertFalse(state.canLoadMore)
    }

    @Test fun aFailedPageCanBeTriedAgain() {
        secondPageFails = true
        search("blade")
        more()
        assertNotNull(state.moreError)
        assertTrue(state.canLoadMore)
        secondPageFails = false
        more()
        assertEquals(listOf("Blade 1", "Blade 2"), titles)
    }

    @Test fun aNewSearchDropsThePageStillOnItsWay() {
        search("blade")
        state.loadMore()
        search("other")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertEquals(listOf("Blade 9"), titles)
        assertFalse(state.loadingMore)
    }
}

package com.mangapill.app.ui.screens

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.MainActivity
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.components.KeepPosition
import com.mangapill.app.ui.screens.home.HomeState
import com.mangapill.app.ui.screens.home.HomeViewModel
import com.mangapill.app.ui.screens.search.SearchScreen
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Search, filters and scroll positions after Android recreated a screen, or closed the app behind it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w393dp-h851dp-xhdpi")
class RecreatedScreensTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).allowMainThreadQueries().build()
    @get:Rule(order = 0) val closing = ClosesAfter { db.close() }
    @get:Rule(order = 1) val rule = createComposeRule()

    @Test fun aRecreatedActivityKeepsItsSearch() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var before: HomeState? = null
            var old: MainActivity? = null
            scenario.onActivity {
                old = it
                before = ViewModelProvider(it)[HomeViewModel::class.java].state.apply { updateQuery("iron"); selectGenre("action"); submit() }
            }
            scenario.recreate()
            scenario.onActivity {
                assertNotSame(old, it)
                val state = ViewModelProvider(it)[HomeViewModel::class.java].state
                assertSame(before, state)
                assertEquals("iron", state.query)
                assertEquals("action", state.genre)
                assertTrue(state.submitted)
            }
        }
    }

    @Test fun aSearchIsRunAgainAndScrolledBackAfterTheAppWasClosed() {
        val http = MockWebServer()
        val atom = "application/atom+xml"
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val entries = (1..60).joinToString("") {
                    """<entry><id>$it</id><title>Iron $it</title><link rel="subsection" type="$atom" href="/s/$it"/></entry>"""
                }
                return MockResponse().setHeader("Content-Type", atom)
                    .setBody("""<feed xmlns="http://www.w3.org/2005/Atom"><title>Root</title><link rel="search" type="$atom" href="/find?q={searchTerms}"/>$entries</feed>""")
            }
        }
        http.start()
        val prefs = AppPrefs(ApplicationProvider.getApplicationContext())
        val server = OpdsServer("r${http.port}", "Test", "http://localhost:${http.port}/")
        prefs.saveOpdsServer(server)
        val repo = MangaRepository(db, prefs)
        val scope = MainScope()
        try {
            val saved = HomeState(repo, scope).apply { selectSource(server.sourceId); searchFor("iron") }.save()
            saved.putInt("resultsAt", 31)
            saved.putInt("resultsOffset", 40)
            val state = HomeState(repo, scope, saved)
            // Closed again before the results are back: the position is not forgotten.
            assertEquals(31, state.save().getInt("resultsAt"))
            rule.setContent { SearchScreen(state, repo, {}, { _: Manga, _ -> }) }
            rule.waitUntil(20_000) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
                rule.waitForIdle()
                state.results.size == 60 && state.resultsGrid.firstVisibleItemIndex > 0
            }
            assertEquals("iron", state.query)
            assertEquals(31, state.resultsGrid.firstVisibleItemIndex)
            // Another search starts at the top.
            rule.runOnIdle { state.selectGenre("action") }
            rule.waitForIdle()
            assertEquals(0, state.resultsGrid.firstVisibleItemIndex)
        } finally {
            scope.cancel()
            prefs.removeOpdsServer(server.id)
            http.shutdown()
        }
    }

    @Test fun aListGoesBackToItsPlaceOnceItsRowsAreThere() {
        val restoration = StateRestorationTester(rule)
        lateinit var list: LazyListState
        lateinit var load: () -> Unit
        restoration.setContent {
            // The screen loads its rows again each time it is created.
            var loaded by remember { mutableStateOf(false) }
            load = { loaded = true }
            list = rememberLazyListState()
            KeepPosition(list, ready = loaded)
            LazyColumn(state = list) { items(if (loaded) 100 else 1) { Text("Row $it", Modifier.fillMaxWidth().height(50.dp)) } }
        }
        rule.runOnIdle { load() }
        rule.runOnIdle { kotlinx.coroutines.runBlocking { list.scrollToItem(60) } }
        val before = list
        restoration.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        assertNotSame(before, list)
        assertEquals("the rows are not there yet", 0, list.firstVisibleItemIndex)
        rule.runOnIdle { load() }
        rule.waitForIdle()
        assertEquals(60, list.firstVisibleItemIndex)
    }
}

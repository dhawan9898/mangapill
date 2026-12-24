package com.mangapill.app

import com.mangapill.app.ui.theme.OledBackground
import com.mangapill.app.ui.components.rememberOnline
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import android.os.Bundle
import androidx.lifecycle.withResumed
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.ui.navigation.AdaptiveAppScaffold
import com.mangapill.app.ui.navigation.NavigationDestination
import com.mangapill.app.ui.navigation.Routes
import com.mangapill.app.ui.screens.details.MangaDetailsScreen
import com.mangapill.app.ui.screens.search.SearchScreen
import com.mangapill.app.data.repository.HistoryEntry
import com.mangapill.app.ui.navigation.navigateToTab
import com.mangapill.app.ui.screens.home.HomeScreen
import com.mangapill.app.ui.screens.home.HomeViewModel
import com.mangapill.app.ui.screens.library.LibraryScreen
import com.mangapill.app.ui.screens.reader.DualModeReaderScreen
import com.mangapill.app.ui.screens.settings.SettingsScreen
import com.mangapill.app.ui.theme.MangapillTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first
import com.mangapill.app.ui.components.GenreOnboardingSheet
import com.mangapill.app.ui.components.OfflineBanner
import com.mangapill.app.ui.components.UpdateBanner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    private val home: HomeViewModel by viewModels()

    // Back in front: pick up what other devices did. Leaving: send what was read here.
    override fun onStart() {
        super.onStart()
        (application as MangapillApp).cloud.schedule(delayMs = 0)
        val updates = (application as MangapillApp).appUpdates
        lifecycleScope.launch { updates.checkIfDue() }
    }

    override fun onStop() {
        (application as MangapillApp).cloud.schedule(delayMs = 0)
        super.onStop()
    }


    /** The volume keys turn pages while the reader asks for them (Reader options). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        com.mangapill.app.ui.screens.reader.ReaderKeys.handle(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        com.mangapill.app.ui.screens.reader.ReaderKeys.handle(event) || super.onKeyUp(keyCode, event)

    /** A search asked for by a link (AniStream's "Read the manga"); consumed by the UI. */
    private val linkSearch = mutableStateOf<String?>(null)
    /** A chapter a link asked for (the home-screen widget). */
    private val linkReader = mutableStateOf<String?>(null)

    /** The new-chapter notification asked for the Updates list; consumed by the library. */
    private val linkUpdates = mutableStateOf(false)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        CrossApp.searchFrom(intent)?.let { linkSearch.value = it }
        CrossApp.readerFrom(intent)?.let { linkReader.value = it }
        if (CrossApp.isUpdates(intent)) linkUpdates.value = true
    }

    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            CrossApp.searchFrom(intent)?.let { linkSearch.value = it }
            CrossApp.readerFrom(intent)?.let { linkReader.value = it }
            if (CrossApp.isUpdates(intent)) linkUpdates.value = true
        }

        val repository = (application as MangapillApp).repository

        setContent {
            val theme by repository.prefs.theme.collectAsState()
            val clearGlass by repository.prefs.clearGlass.collectAsState()
            val reduceMotion by repository.prefs.reduceMotion.collectAsState()
            val navController = rememberNavController()
            val currentEntry by navController.currentBackStackEntryAsState()
            val onReader = currentEntry?.destination?.route == Routes.READER
            // The reader is a black page in every theme, so its system bar icons must be light.
            MangapillTheme(theme = theme, clearGlass = clearGlass, darkPage = onReader) {
                // Lives above the NavHost, in a ViewModel, so query, filters and scroll position survive
                // navigation and Android recreating the activity.
                val homeState = home.state

                val openManga: (Manga) -> Unit = { m -> navController.navigateOnce(Routes.manga(m.sourceId, m.id)) }
                val readChapter: (Manga, Chapter) -> Unit = { m, ch ->
                    navController.navigateOnce(Routes.reader(m.sourceId, m.id, ch.id, ch.chapterNumber))
                }
                val continueReading: (HistoryEntry) -> Unit = { e ->
                    // Opens the series page (with its own Continue button), not the chapter itself.
                    openManga(e.manga)
                }

                // Opened from a link: show that search.
                val pendingSearch by linkSearch
                LaunchedEffect(pendingSearch) {
                    val q = pendingSearch ?: return@LaunchedEffect
                    linkSearch.value = null
                    homeState.searchFor(q)
                    // On a cold start the graph may not be set and the first screen not yet resumed.
                    navController.whenReady { navigateToTab(NavigationDestination.SEARCH) }
                }

                val pendingReader by linkReader
                LaunchedEffect(pendingReader) {
                    val route = pendingReader ?: return@LaunchedEffect
                    linkReader.value = null
                    navController.whenReady { navigate(route) }
                }

                val pendingUpdates by linkUpdates
                LaunchedEffect(pendingUpdates) {
                    if (!pendingUpdates) return@LaunchedEffect
                    // The library itself, not whatever was last open on top of it.
                    navController.whenReady {
                        navigate(NavigationDestination.LIBRARY.route) {
                            popUpTo(graph.findStartDestination().id)
                            launchSingleTop = true
                        }
                    }
                }

                // First launch with no history: which genres does the reader like? (Asked once.)
                var askGenres by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    if (!repository.prefs.onboardingDone) {
                        val empty = repository.historyEntries().first().isEmpty()
                        if (empty) askGenres = true else repository.prefs.markOnboardingDone()
                    }
                }
                if (askGenres) {
                    GenreOnboardingSheet { picked ->
                        if (picked.isNotEmpty()) repository.prefs.setPickedGenres(picked)
                        repository.prefs.markOnboardingDone()
                        askGenres = false
                        homeState.refreshFavouriteGenres()
                    }
                }

                // While offline the notice takes its own strip and the screen starts below it, so it
                // never covers a search field, Back button or header. The reader stays full screen.
                val showOffline = !rememberOnline() && !onReader
                Column(Modifier.fillMaxSize().background(OledBackground)) {
                if (showOffline) OfflineBanner()
                val appUpdates = (application as MangapillApp).appUpdates
                val update by appUpdates.available.collectAsState()
                val dismissed by appUpdates.dismissed.collectAsState()
                val notice = update?.takeIf {
                    !showOffline && it.version != dismissed && currentEntry?.destination?.route == NavigationDestination.HOME.route
                }
                if (notice != null) {
                    UpdateBanner(
                        version = notice.version,
                        onUpdate = { navController.navigateToTab(NavigationDestination.SETTINGS) },
                        onLater = { appUpdates.dismiss(notice.version) }
                    )
                }
                Box(
                    Modifier.weight(1f).fillMaxWidth()
                        // The notice already sits under the status bar; screens must not pad for it again.
                        .then(if (showOffline || notice != null) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)
                ) {
                AdaptiveAppScaffold(navController = navController) {
                    NavHost(
                        navController = navController,
                        startDestination = NavigationDestination.HOME.route,
                        // Tabs cross-fade; pushed screens spring in and scale away.
                        enterTransition = { if (reduceMotion) EnterTransition.None else fadeIn(tween(220)) + scaleIn(spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.96f) },
                        exitTransition = { if (reduceMotion) ExitTransition.None else fadeOut(tween(160)) + scaleOut(tween(220), targetScale = 0.98f) },
                        popEnterTransition = { if (reduceMotion) EnterTransition.None else fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.98f) },
                        popExitTransition = { if (reduceMotion) ExitTransition.None else fadeOut(tween(160)) + scaleOut(spring(stiffness = Spring.StiffnessMediumLow), targetScale = 0.94f) }
                    ) {
                        composable(NavigationDestination.HOME.route) {
                            HomeScreen(
                                state = homeState,
                                repository = repository,
                                onMangaSelect = openManga,
                                onReadChapter = readChapter,
                                onContinue = continueReading,
                                onOpenSearch = { navController.navigateToTab(NavigationDestination.SEARCH) }
                            )
                        }

                        composable(NavigationDestination.SEARCH.route) {
                            SearchScreen(
                                state = homeState,
                                repository = repository,
                                onMangaSelect = openManga,
                                onReadChapter = readChapter
                            )
                        }

                        composable(
                            route = Routes.MANGA,
                            arguments = listOf(
                                navArgument("src") { type = NavType.StringType; defaultValue = "mangapill" },
                                navArgument("id") { type = NavType.StringType; defaultValue = "" }
                            ),
                            enterTransition = { if (reduceMotion) EnterTransition.None else slideInHorizontally(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) { it / 3 } + fadeIn(tween(220)) },
                            popExitTransition = { if (reduceMotion) ExitTransition.None else slideOutHorizontally(tween(240)) { it / 3 } + fadeOut(tween(200)) }
                        ) { entry ->
                            val src = entry.arguments?.getString("src").orEmpty()
                            val id = entry.arguments?.getString("id").orEmpty()
                            MangaDetailsScreen(
                                sourceId = src,
                                mangaId = id,
                                repository = repository,
                                onBack = { navController.popBackStack() },
                                onChapterSelect = { ch ->
                                    navController.navigateOnce(Routes.reader(src, id, ch.id, ch.chapterNumber))
                                },
                                // The series now lives at another source: its page takes this one's place.
                                onMoved = { moved -> replaceWith(navController, Routes.manga(moved.sourceId, moved.id)) }
                            )
                        }

                        composable(
                            route = Routes.READER,
                            arguments = listOf(
                                navArgument("src") { type = NavType.StringType; defaultValue = "mangapill" },
                                navArgument("manga") { type = NavType.StringType; defaultValue = "" },
                                navArgument("chapter") { type = NavType.StringType; defaultValue = "" },
                                navArgument("num") { type = NavType.FloatType; defaultValue = 0f }
                            )
                        ) { entry ->
                            val src = entry.arguments?.getString("src").orEmpty()
                            val manga = entry.arguments?.getString("manga").orEmpty()
                            val chapter = entry.arguments?.getString("chapter").orEmpty()
                            val num = entry.arguments?.getFloat("num") ?: 0f
                            DualModeReaderScreen(
                                sourceId = src,
                                mangaId = manga,
                                chapterId = chapter,
                                chapterNumber = num,
                                repository = repository,
                                onBack = { navController.popBackStack() },
                                onOpenChapter = { next: Chapter -> openChapterReplacing(navController, src, manga, next) }
                            )
                        }

                        composable(NavigationDestination.LIBRARY.route) {
                            LibraryScreen(
                                repository = repository,
                                onMangaSelect = openManga,
                                onContinue = continueReading,
                                onBrowse = { navController.navigateToTab(NavigationDestination.HOME) },
                                onReadChapter = readChapter,
                                showUpdates = linkUpdates.value,
                                onUpdatesShown = { linkUpdates.value = false }
                            )
                        }

                        composable(NavigationDestination.SETTINGS.route) {
                            SettingsScreen(repository = repository)
                        }
                    }
                }
                }
                }
            }
        }
    }

    /** Opens [route] in place of the current screen, so Back does not return to it. */
    private fun replaceWith(nav: NavHostController, route: String) {
        val currentId = nav.currentDestination?.id
        nav.navigate(route) {
            if (currentId != null) popUpTo(currentId) { inclusive = true }
        }
    }

    /** Prev/next inside the reader replaces the current reader entry so Back returns to the manga page. */
    private fun openChapterReplacing(nav: NavHostController, src: String, manga: String, chapter: Chapter) {
        val currentId = nav.currentDestination?.id
        nav.navigateOnce(Routes.reader(src, manga, chapter.id, chapter.chapterNumber)) {
            if (currentId != null) popUpTo(currentId) { inclusive = true }
        }
    }
}

/**
 * Runs [action] once the graph is set and the current screen is resumed: a link that opens the app
 * from cold (widget row, sibling app) arrives before either. A link that matches no destination
 * (another app can send any mangapill:// link) is ignored rather than crashing.
 */
private suspend fun NavHostController.whenReady(action: NavHostController.() -> Unit) {
    val entry = currentBackStackEntryFlow.first()
    entry.lifecycle.withResumed { }
    try {
        action()
    } catch (e: IllegalArgumentException) {
        com.mangapill.app.data.ErrorReporter.report("link", e.message ?: "Link navigation failed", e)
    } catch (e: IllegalStateException) {
        com.mangapill.app.data.ErrorReporter.report("link", e.message ?: "Link navigation failed", e)
    }
}

/**
 * Navigates only while the current screen is fully on screen. A second tap that lands during the
 * transition (a quick double tap on a chapter, a cover or "Next") would otherwise open the
 * destination twice.
 */
private fun NavHostController.navigateOnce(route: String, builder: androidx.navigation.NavOptionsBuilder.() -> Unit = {}) {
    val state = currentBackStackEntry?.lifecycle?.currentState
    if (state == null || state == androidx.lifecycle.Lifecycle.State.RESUMED) navigate(route, builder)
}

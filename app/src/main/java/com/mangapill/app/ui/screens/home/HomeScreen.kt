package com.mangapill.app.ui.screens.home

import com.mangapill.app.ui.theme.TextSecondary
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.mangapill.app.ui.theme.PurpleAccent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.repository.HistoryEntry
import com.mangapill.app.data.repository.HomeRail
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.components.StateMessage
import com.mangapill.app.ui.components.Wordmark
import androidx.compose.ui.platform.LocalContext
import com.mangapill.app.MangapillApp
import com.mangapill.app.ui.screens.settings.AccountButton
import com.mangapill.app.ui.components.glass.GlassIconButton
import com.mangapill.app.ui.components.glass.liquidGlass
import com.mangapill.app.ui.components.manga.IntroCardSheet
import com.mangapill.app.ui.navigation.bottomContentPadding
import com.mangapill.app.ui.theme.TextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home, laid out like AniStream's and CineStream's: the wordmark with Categories and Search, a
 * billboard carousel of the most popular titles, Continue Reading, a Top 10, and rails of
 * MangaDex lists (latest, top rated, genres, manhwa, completed). Each rail loads when it scrolls
 * into view and stays loaded, so coming back to Home is instant.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeState,
    repository: MangaRepository,
    onMangaSelect: (Manga) -> Unit,
    onReadChapter: (Manga, Chapter) -> Unit,
    onContinue: (HistoryEntry) -> Unit,
    onOpenSearch: () -> Unit
) {
    LaunchedEffect(Unit) { state.start() }

    val savedHistory by remember { repository.historyEntries() }.collectAsState(initial = null)
    val savedFavorites by remember { repository.bookmarkedManga() }.collectAsState(initial = null)
    val history = savedHistory.orEmpty()
    val favorites = savedFavorites.orEmpty()
    val ownRowsLoaded = savedHistory != null && savedFavorites != null
    LaunchedEffect(ownRowsLoaded) { if (ownRowsLoaded) state.ownRowsShown() }
    LaunchedEffect(history.firstOrNull()?.manga?.key) { state.refreshRecommendations(history.firstOrNull()?.manga?.key) }
    LaunchedEffect(history.firstOrNull()?.chapterId) { if (history.isNotEmpty()) state.refreshNewChapters() }
    val savedKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    val notInterested by repository.prefs.notInterested.collectAsState()
    val picked by repository.prefs.pickedGenres.collectAsState()
    // Picks made on first launch re-order the genre rails straight away.
    LaunchedEffect(picked) { if (picked.isNotEmpty()) state.refreshFavouriteGenres() }

    var peek by remember { mutableStateOf<Manga?>(null) }
    var showCategories by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val reduceMotion by repository.prefs.reduceMotion.collectAsState()
    val peekTipSeen by repository.prefs.peekTipSeen.collectAsState()
    var openingKey by remember { mutableStateOf<String?>(null) }
    // Using the quick look once is as good as reading the tip about it.
    LaunchedEffect(peek != null) { if (peek != null) repository.prefs.markPeekTipSeen() }

    // The billboard's "Read" goes straight into the chapter to read next; the series page is the
    // fallback when the chapter list cannot be loaded.
    val readNow: (Manga) -> Unit = { m ->
        if (openingKey == null) {
            openingKey = m.key
            scope.launch {
                try {
                    val chapter = runCatching { repository.chapterToRead(m.sourceId, m.id) }.getOrNull()
                    // Navigation must happen on the main thread, whichever thread the lookup ended on.
                    withContext(Dispatchers.Main.immediate) {
                        if (chapter != null) onReadChapter(m, chapter) else onMangaSelect(m)
                    }
                } finally {
                    openingKey = null
                }
            }
        }
    }

    // "See all" and Categories both end on the Search tab with the matching filter applied.
    val openFiltered: (HomeRail.SeeAll) -> Unit = { f ->
        state.updateQuery("")
        state.clearFilters()
        f.genre?.let(state::selectGenre)
        f.type?.let(state::selectType)
        f.status?.let(state::selectStatus)
        onOpenSearch()
    }

    @Composable
    fun rail(r: HomeRail): List<Manga>? {
        LaunchedEffect(r) { state.loadRail(r) }
        return (state.rails[r] as? RailState.Ready)?.items
    }

    // Pull down from the top to reload every rail, like CineStream's Home. The rows stay on screen
    // while they reload (HomeState.refreshHome), so only the bubble shows that work is going on.
    val pull = rememberPullToRefreshState()
    // Clipped: the idle refresh bubble waits above the top edge, which offline is the notice's strip.
    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = state::refreshHome,
        state = pull,
        modifier = Modifier.fillMaxSize().clipToBounds(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pull,
                isRefreshing = state.refreshing,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding(),
                containerColor = PurpleAccent,
                color = Color.White
            )
        }
    ) {
    if (ownRowsLoaded || !state.waitForOwnRows) LazyColumn(
        state = state.homeList,
        contentPadding = PaddingValues(bottom = bottomContentPadding()),
        verticalArrangement = Arrangement.spacedBy(26.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "header") {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 16.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Narrow phones with large text: smaller wordmark, and Categories as an icon.
                val compact = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 330f
                Wordmark(Modifier.weight(1f), fontSize = if (compact) 19.sp else 26.sp)
                Row(
                    Modifier
                        .liquidGlass(RoundedCornerShape(50), 0.06f, base = Color(0x66000000))
                        .clickable { showCategories = true }
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = if (compact) "Categories" else null, tint = TextPrimary, modifier = Modifier.size(15.dp))
                    if (!compact) {
                        Spacer(Modifier.width(5.dp))
                        Text("Categories", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(16.dp))
                }
                val cloud = (LocalContext.current.applicationContext as MangapillApp).cloud
                AccountButton(cloud)
            }
        }

        item(key = "hero") {
            when (val hero = state.rails[HomeRail.POPULAR]) {
                is RailState.Ready -> HeroCarousel(
                    items = hero.items.take(6),
                    isSaved = { it.key in savedKeys },
                    onRead = readNow,
                    autoAdvance = !reduceMotion,
                    openingKey = openingKey,
                    onInfo = { peek = it },
                    onToggleSave = { m -> scope.launch { repository.toggleBookmark(m) } }
                )
                is RailState.Failed -> StateMessage(
                    icon = Icons.Default.CloudOff,
                    title = "Couldn't load manga",
                    message = hero.message,
                    actionLabel = "Try again",
                    onAction = state::refreshHome
                )
                else -> HeroSkeleton()
            }
        }

        if (history.isNotEmpty()) {
            item(key = "continue") {
                Box(Modifier.padding(horizontal = 16.dp)) { ContinueReadingRow(history.take(10), onContinue) { readNow(it.manga) } }
            }
        }

        if (state.newChapters.isNotEmpty()) {
            item(key = "newchapters") {
                val counts = state.newChapters.associate { it.first.key to it.second }
                PosterRail(
                    "New chapters",
                    state.newChapters.map { it.first },
                    onMangaSelect,
                    { peek = it },
                    "Out since you caught up",
                    badgeOf = { m -> counts[m.key]?.let { if (it == 1) "1 new" else "$it new" } }
                )
            }
        }

        if (!peekTipSeen) {
            item(key = "peektip") {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Tip: press and hold a cover for a quick look.", color = TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(
                        "Got it",
                        color = PurpleAccent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { repository.prefs.markPeekTipSeen() }.minimumInteractiveComponentSize().padding(horizontal = 8.dp)
                    )
                }
            }
        }

        item(key = "top10") {
            val r = HomeRail.TOP_NEW
            TopTenRail(r.title, r.subtitle, rail(r), onMangaSelect) { peek = it }
        }
        item(key = "latest") {
            val r = HomeRail.LATEST
            PosterRail(r.title, rail(r), onMangaSelect, { peek = it }, r.subtitle)
        }
        if (favorites.isNotEmpty()) {
            item(key = "mylist") { PosterRail("My List", favorites, onMangaSelect, { peek = it }) }
        }
        state.because?.let { rec ->
            // "Not interested" titles leave the rail at once.
            val items = rec.items.filter { it.key !in notInterested }
            if (items.size >= MIN_BECAUSE) item(key = "because") {
                PosterRail("Because you read ${rec.seed.title}", items, onMangaSelect, { peek = it }, "More ${rec.genre} picked for you")
            }
        }
        // The reader's favourite genres lead ("Because you like Fantasy"), then the usual order.
        val genreRails = listOf(HomeRail.ACTION, HomeRail.ROMANCE, HomeRail.FANTASY, HomeRail.COMEDY, HomeRail.ISEKAI)
        val favourites = state.favouriteGenres.mapNotNull { slug -> genreRails.firstOrNull { it.seeAll?.genre == slug } }.distinct()
        (favourites + HomeRail.TOP_RATED + genreRails.filter { it !in favourites } + HomeRail.MANHWA + HomeRail.COMPLETED).forEach { r ->
            item(key = r.name) {
                val items = rail(r)
                // A rail that could not load is left out rather than shown empty.
                if (state.rails[r] !is RailState.Failed) {
                    val title = if (r in favourites) "Because you like ${r.title}" else r.title
                    PosterRail(title, items, onMangaSelect, { peek = it }, r.subtitle, r.seeAll?.let { f -> { openFiltered(f) } })
                }
            }
        }
    }
    }

    if (showCategories) {
        FilterSheet(state, repository) {
            showCategories = false
            if (state.activeFilterCount > 0) onOpenSearch()
        }
    }

    peek?.let { m ->
        IntroCardSheet(
            manga = m,
            repository = repository,
            onDismiss = { peek = null },
            onOpenDetails = {
                peek = null
                onMangaSelect(m)
            },
            onChapter = { ch ->
                peek = null
                onReadChapter(m, ch)
            }
        )
    }
}

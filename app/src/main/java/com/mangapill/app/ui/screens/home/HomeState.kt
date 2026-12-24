package com.mangapill.app.ui.screens.home

import android.app.Application
import android.os.Bundle
import androidx.compose.foundation.lazy.LazyListState
import androidx.core.os.bundleOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.mangapill.app.MangapillApp
import androidx.compose.runtime.mutableStateMapOf
import com.mangapill.app.data.repository.HomeRail

import com.mangapill.app.data.ErrorText
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.SearchFilters
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.repository.Recommendation
import com.mangapill.app.data.repository.SourceResults
import com.mangapill.app.data.repository.appendResults
import com.mangapill.app.ui.components.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * Holds [HomeState] while Android recreates the activity (dark mode, font size, folding, split screen),
 * and across the app being closed in the background: what was searched for and where the lists stood.
 */
class HomeViewModel(app: Application, handle: SavedStateHandle) : AndroidViewModel(app) {
    val state = HomeState((app as MangapillApp).repository, viewModelScope, handle.get<Bundle>(SAVED))

    init {
        handle.setSavedStateProvider(SAVED) { state.save() }
    }

    private companion object {
        const val SAVED = "home"
    }
}

/**
 * Home and Search screen state. It is held above the NavHost so that going into a manga and coming back
 * keeps the query, filters, the selected source, the loaded rows and the scroll position. [saved]: what
 * [save] gave before the app was closed in the background.
 */
@Stable
class HomeState(
    private val repository: MangaRepository,
    private val scope: CoroutineScope,
    saved: Bundle? = null
) {
    // ---- Inputs ---------------------------------------------------------------------------------
    var query by mutableStateOf(saved?.getString("query").orEmpty())
        private set
    var type by mutableStateOf(saved?.getString("type"))
        private set
    var status by mutableStateOf(saved?.getString("status"))
        private set
    var genre by mutableStateOf(saved?.getString("genre"))
        private set
    /** null = all enabled sources. */
    var source by mutableStateOf(saved?.getString("source"))
        private set
    /** True once the user pressed search / "see all": the suggestion panel closes and the grid takes over. */
    var submitted by mutableStateOf(saved?.getBoolean("submitted") == true)
        private set

    // ---- Search ---------------------------------------------------------------------------------
    var results by mutableStateOf<List<Manga>>(emptyList())
        private set
    var searchPending by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set

    // ---- Further pages --------------------------------------------------------------------------
    var loadingMore by mutableStateOf(false)
        private set
    var moreError by mutableStateOf<String?>(null)
        private set
    /** False once every source has given all it has. */
    var canLoadMore by mutableStateOf(false)
        private set
    /** Source id to the page to ask it for next. */
    private val nextPages = LinkedHashMap<String, Int>()
    /** Source id to the keys it has sent: a page with nothing new is that source's end. */
    private val seenBySource = HashMap<String, HashSet<String>>()
    private var moreJob: Job? = null

    // ---- Home (MangaDex rails) --------------------------------------------------------------------
    /** Each rail's state; a rail loads the first time it is shown and stays loaded. */
    val rails = mutableStateMapOf<HomeRail, RailState>()
    var because by mutableStateOf<Recommendation?>(null)
        private set
    /** Followed series with chapters out since the reader caught up (series to new-chapter count). */
    var newChapters by mutableStateOf<List<Pair<Manga, Int>>>(emptyList())
        private set

    /** Genre slugs the reader reads most: their rails lead Home as "Because you like ...". */
    var favouriteGenres by mutableStateOf<List<String>>(emptyList())
        private set
    val homeList = LazyListState(saved?.getInt("homeAt") ?: 0, saved?.getInt("homeOffset") ?: 0)

    /** Home waits for the reader's own rows before it is first shown, or its position would be off by them. */
    var waitForOwnRows by mutableStateOf(homeList.firstVisibleItemIndex > 0)
        private set

    fun ownRowsShown() { waitForOwnRows = false }

    val resultsGrid = LazyGridState()

    /** Where the results stood when the app was closed; they have to be searched for again first. */
    private var resultsAt: Pair<Int, Int>? = saved?.getInt("resultsAt")?.takeIf { it > 0 }?.let { it to saved.getInt("resultsOffset") }

    fun save(): Bundle {
        val waiting = resultsAt
        return bundleOf(
            "query" to query, "type" to type, "status" to status, "genre" to genre, "source" to source, "submitted" to submitted,
            "homeAt" to homePosition(), "homeOffset" to homeList.firstVisibleItemScrollOffset,
            "resultsAt" to (waiting?.first ?: resultsGrid.firstVisibleItemIndex),
            "resultsOffset" to (waiting?.second ?: resultsGrid.firstVisibleItemScrollOffset)
        )
    }

    /** Home's position without the rows that are worked out after it is shown: they push in above it. */
    private fun homePosition(): Int {
        val first = homeList.layoutInfo.visibleItemsInfo.firstOrNull()?.key
        var at = homeList.firstVisibleItemIndex
        if (newChapters.isNotEmpty() && first !in BEFORE_NEW_CHAPTERS) at--
        if ((because?.items?.size ?: 0) >= MIN_BECAUSE && first !in BEFORE_NEW_CHAPTERS && first !in BEFORE_BECAUSE) at--
        return at.coerceAtLeast(0)
    }

    /** Called when results were put on screen: goes back to where they stood, once there are enough. */
    suspend fun restoreResultsPosition() {
        val (index, offset) = resultsAt ?: return
        val moved = resultsGrid.firstVisibleItemIndex > 0 || resultsGrid.firstVisibleItemScrollOffset > 0
        // Still loading, or the search failed and can be tried again.
        if (!moved && results.size < index && (searchPending || searchError != null)) return
        resultsAt = null
        if (!moved && results.isNotEmpty()) resultsGrid.scrollToItem(index.coerceAtMost(results.size), offset)
    }

    /** Another search starts at the top of its results. */
    private fun newSearch(debounce: Boolean) {
        resultsAt = null
        runSearch(debounce)
        scope.launch { resultsGrid.scrollToItem(0) }
    }

    val filters: SearchFilters get() = SearchFilters(query.trim(), type, genre, status)
    val activeFilterCount: Int get() = listOfNotNull(type, status, genre).size
    val isSearching: Boolean get() = query.trim().length >= 2 || filters.hasFilters

    private var searchJob: Job? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        loadRail(HomeRail.POPULAR)
        scope.launch { because = runCatching { repository.becauseYouRead(null) }.getOrNull() }
        scope.launch { favouriteGenres = runCatching { repository.favouriteGenres() }.getOrDefault(emptyList()) }
        refreshNewChapters()
        // Restored after the app was closed in the background: the results are looked up again.
        if (isSearching && searchJob == null) runSearch(debounce = false)
    }

    /** Re-checks the followed series for new chapters (start, pull to refresh, after reading). */
    fun refreshNewChapters() {
        scope.launch { runCatching { repository.newChapters() }.getOrNull()?.let { newChapters = it } }
    }

    fun updateQuery(value: String) {
        query = value
        submitted = false
        newSearch(debounce = true)
    }

    /** Runs the current search again after it failed. */
    fun retrySearch() = runSearch(debounce = false)

    fun submit() {
        submitted = true
        if (query.isNotBlank()) repository.prefs.addRecentSearch(query)
    }

    fun searchFor(text: String) {
        query = text
        submitted = true
        repository.prefs.addRecentSearch(text)
        newSearch(debounce = false)
    }

    fun selectType(value: String?) { if (type != value) { type = value; newSearch(false) } }
    fun selectStatus(value: String?) { if (status != value) { status = value; newSearch(false) } }
    fun selectGenre(value: String?) { if (genre != value) { genre = value; newSearch(false) } }

    fun clearFilters() {
        if (activeFilterCount == 0) return
        type = null; status = null; genre = null
        newSearch(false)
    }

    fun selectSource(id: String?) {
        if (id == source) return
        source = id
        newSearch(debounce = false)
    }

    /** Called when the user enables/disables sources in Settings. */
    fun onEnabledSourcesChanged(enabled: Set<String>) {
        val previous = knownEnabled
        knownEnabled = enabled
        if (!started || previous == null || previous == enabled) return
        if (source != null && source !in enabled) source = null
        runSearch(debounce = false)
    }

    private var recommendationJob: Job? = null
    private var knownEnabled: Set<String>? = null
    private var lastHistoryKey: String? = UNSET

    /** Re-computes "Because you read X" when the most recently read title changes. */
    /** Re-reads the favourite genres (after the first-launch picks, or when history changes). */
    fun refreshFavouriteGenres() {
        scope.launch { runCatching { repository.favouriteGenres() }.getOrNull()?.let { favouriteGenres = it } }
    }

    fun refreshRecommendations(latestHistoryKey: String?) {
        val previous = lastHistoryKey
        lastHistoryKey = latestHistoryKey
        // The first call only records the state; the dashboard load already computes the row.
        if (!started || previous == UNSET || previous == latestHistoryKey) return
        recommendationJob?.cancel()
        recommendationJob = scope.launch {
            runCatching { repository.favouriteGenres() }.getOrNull()?.let { favouriteGenres = it }
            runCatching { repository.becauseYouRead(null) }.getOrNull()?.let { because = it }
        }
    }

    private val railJobs = HashMap<HomeRail, Job>()

    /** True while a pull to refresh is reloading the rails (drives the refresh indicator). */
    var refreshing by mutableStateOf(false)
        private set

    /**
     * Loads [rail] unless it is loaded or loading already ([force]: load it again).
     * A forced reload keeps the rail's current titles on screen until the new ones arrive, and keeps
     * them if the reload fails, so refreshing never blanks a rail that was working. A newer load of
     * the same rail cancels the older one, so a slow earlier answer cannot overwrite a fresher one.
     */
    fun loadRail(rail: HomeRail, force: Boolean = false): Job? {
        val current = rails[rail]
        if (!force && (current is RailState.Ready || current is RailState.Loading)) return null
        if (current !is RailState.Ready) rails[rail] = RailState.Loading
        railJobs[rail]?.cancel()
        val job = scope.launch {
            val next = try {
                RailState.Ready(repository.homeRail(rail, force))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RailState.Failed(ErrorText.describe(e))
            }
            if (next is RailState.Failed && rails[rail] is RailState.Ready) return@launch
            rails[rail] = next
        }
        railJobs[rail] = job
        job.invokeOnCompletion { if (railJobs[rail] === job) railJobs.remove(rail) }
        return job
    }

    /** Pull to refresh / Try again: every rail that was shown loads again. */
    fun refreshHome() {
        if (refreshing) return
        val targets = (rails.keys + HomeRail.POPULAR).toSet()
        refreshing = true
        scope.launch {
            try {
                targets.mapNotNull { loadRail(it, force = true) }.joinAll()
                runCatching { repository.newChapters() }.getOrNull()?.let { newChapters = it }
                runCatching { repository.becauseYouRead(null) }.getOrNull()?.let { because = it }
            } finally {
                refreshing = false
            }
        }
    }

    /** The end of the results is on screen: asks every source that may have more for its next page. */
    fun loadMore() {
        if (loadingMore || searchPending || !canLoadMore) return
        val asked = LinkedHashMap(nextPages)
        val f = filters
        loadingMore = true
        moreError = null
        moreJob = scope.launch {
            try {
                val more = repository.searchMore(f, asked)
                val fresh = more.bySource.map { (id, items) ->
                    val seen = seenBySource.getOrPut(id) { HashSet() }
                    val new = items.filter { seen.add(it.key) }
                    val page = asked.getValue(id)
                    if (new.isEmpty() || page >= MAX_PAGES) nextPages.remove(id) else nextPages[id] = page + 1
                    new
                }
                val before = results.size
                results = appendResults(results, fresh)
                if (results.size == before && more.failures.isNotEmpty()) moreError = ErrorText.summarize(more.failures)
                canLoadMore = nextPages.isNotEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                moreError = friendlyError(e)
            }
            loadingMore = false
        }
    }

    private fun resetPages() {
        moreJob?.cancel()
        loadingMore = false
        moreError = null
        canLoadMore = false
        nextPages.clear()
        seenBySource.clear()
    }

    private fun startPages(answered: List<String>) {
        results.forEach { seenBySource.getOrPut(it.sourceId) { HashSet() }.add(it.key) }
        answered.forEach { nextPages[it] = 2 }
        canLoadMore = results.isNotEmpty() && nextPages.isNotEmpty()
    }

    private fun runSearch(debounce: Boolean) {
        searchJob?.cancel()
        resetPages()
        if (!isSearching) {
            results = emptyList()
            searchPending = false
            searchError = null
            return
        }
        val f = filters
        val src = source
        // Pending from the first keystroke, so "No matches" cannot flash before the search starts.
        searchPending = true
        searchError = null
        searchJob = scope.launch {
            if (debounce) delay(300)
            var first = true
            collectSafely(repository.searchStream(f, src)) { r ->
                // Keep the previous results on screen until the new query has something to show.
                if (r.items.isNotEmpty() || r.done || !first) {
                    results = r.items
                    if (r.items.isNotEmpty()) first = false
                }
                searchPending = !r.done
                if (r.done) startPages(r.answered)
                if (r.done && r.items.isEmpty() && r.failures.isNotEmpty()) searchError = ErrorText.summarize(r.failures)
            }.onFailure { searchError = friendlyError(it) }
            searchPending = false
        }
    }

    /** Collects [flow], turning a thrown error into a failed Result instead of crashing the screen. */
    private suspend fun collectSafely(flow: Flow<SourceResults>, onEach: (SourceResults) -> Unit): Result<Unit> =
        try {
            flow.collect { onEach(it) }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    private companion object {
        const val UNSET = "\u0000unset"
        /** A stop for a source that never runs out of "new" titles. */
        const val MAX_PAGES = 25
        /** Rows of Home (their keys) above "New chapters", and those between it and "Because you read". */
        val BEFORE_NEW_CHAPTERS = setOf<Any?>("header", "hero", "continue", "newchapters")
        val BEFORE_BECAUSE = setOf<Any?>("peektip", "top10", "latest", "mylist", "because")
    }
}

/** "Because you read" is shown from this many titles on. */
internal const val MIN_BECAUSE = 4

sealed interface RailState {
    data object Loading : RailState
    data class Ready(val items: List<Manga>) : RailState
    data class Failed(val message: String) : RailState
}

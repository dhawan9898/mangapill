package com.mangapill.app.ui.screens.home

import androidx.compose.foundation.lazy.LazyListState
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
import com.mangapill.app.ui.components.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * Home screen state. It is held above the NavHost so that going into a manga and coming back keeps the
 * query, filters, the selected source, the loaded rows and the scroll position.
 */
@Stable
class HomeState(
    private val repository: MangaRepository,
    private val scope: CoroutineScope
) {
    // ---- Inputs ---------------------------------------------------------------------------------
    var query by mutableStateOf("")
        private set
    var type by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var genre by mutableStateOf<String?>(null)
        private set
    /** null = all enabled sources. */
    var source by mutableStateOf<String?>(null)
        private set
    /** True once the user pressed search / "see all": the suggestion panel closes and the grid takes over. */
    var submitted by mutableStateOf(false)
        private set

    // ---- Search ---------------------------------------------------------------------------------
    var results by mutableStateOf<List<Manga>>(emptyList())
        private set
    var searchPending by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set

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
    val homeList = LazyListState()

    val resultsGrid = LazyGridState()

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
    }

    /** Re-checks the followed series for new chapters (start, pull to refresh, after reading). */
    fun refreshNewChapters() {
        scope.launch { runCatching { repository.newChapters() }.getOrNull()?.let { newChapters = it } }
    }

    fun updateQuery(value: String) {
        query = value
        submitted = false
        runSearch(debounce = true)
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
        runSearch(debounce = false)
    }

    fun selectType(value: String?) { if (type != value) { type = value; runSearch(false) } }
    fun selectStatus(value: String?) { if (status != value) { status = value; runSearch(false) } }
    fun selectGenre(value: String?) { if (genre != value) { genre = value; runSearch(false) } }

    fun clearFilters() {
        if (activeFilterCount == 0) return
        type = null; status = null; genre = null
        runSearch(false)
    }

    fun selectSource(id: String?) {
        if (id == source) return
        source = id
        runSearch(debounce = false)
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

    private fun runSearch(debounce: Boolean) {
        searchJob?.cancel()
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
    }
}

sealed interface RailState {
    data object Loading : RailState
    data class Ready(val items: List<Manga>) : RailState
    data class Failed(val message: String) : RailState
}

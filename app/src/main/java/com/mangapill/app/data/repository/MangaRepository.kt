package com.mangapill.app.data.repository

import androidx.room.withTransaction
import com.mangapill.app.data.download.ChapterDownloads
import com.mangapill.app.data.download.DownloadRequest
import com.mangapill.app.data.download.DownloadedTitle
import com.mangapill.app.data.imports.LocalLibrary
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.BookmarkEntity
import com.mangapill.app.data.local.ChapterProgressEntity
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.BookmarkStatus
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ChapterProgress
import com.mangapill.app.data.model.Genres
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.MangaStatus
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.model.SearchFilters
import com.mangapill.app.data.model.SourceInfo
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.scraper.BaseScraper
import com.mangapill.app.data.scraper.LocalScraper
import com.mangapill.app.data.scraper.MangaDexScraper
import com.mangapill.app.data.scraper.ScraperException
import com.mangapill.app.data.scraper.SourceRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A row of the reading-history screen. */
data class HistoryEntry(
    val manga: Manga,
    val chapterId: String,
    val chapterNumber: Float,
    val lastReadPage: Int,
    val progress: Float,
    val lastReadAt: Long
)

/** A saved title and its category. */
data class LibraryEntry(val manga: Manga, val status: BookmarkStatus)

/** A followed series with [count] new chapters, the newest numbered [latest]. */
data class SeriesUpdate(val manga: Manga, val count: Int, val latest: Float, val foundAt: Long)

/** Results merged from several sources, emitted every time one more source answers. */
data class SourceResults(
    val items: List<Manga>,
    /** Sources still loading. */
    val pending: Int,
    /** "Source: reason" for every source that failed or timed out. */
    val failures: List<String>,
    /** Ids of the sources whose titles are in [items]: those that can be asked for a further page. */
    val answered: List<String> = emptyList()
) {
    val done: Boolean get() = pending == 0
}

/** One further page of each source asked. A source that failed is not in [bySource]. */
data class MorePages(val bySource: Map<String, List<Manga>>, val failures: List<String>)

data class Recommendation(val seed: Manga, val genre: String, val items: List<Manga>)

class MangaRepository(
    internal val db: AppDatabase,
    val prefs: AppPrefs,
    val downloads: ChapterDownloads? = null,
    /** The comic files the reader imported. */
    val local: LocalLibrary? = null
) {

    /** Built-in sources plus the user's OPDS servers; re-read after servers are added or removed. */
    val sources: List<SourceInfo>
        get() = SourceRegistry.all.map { SourceInfo(it.sourceId, it.sourceName, it.isExperimental) }

    private class CacheEntry(val at: Long, val value: Any)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /** sourceId -> time until which the source is skipped in "all sources" mode after a failure. */
    private val cooldown = ConcurrentHashMap<String, Long>()

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> cacheGet(key: String, ttlMs: Long): T? {
        val hit = cache[key] ?: return null
        return if (System.currentTimeMillis() - hit.at < ttlMs) hit.value as T else null
    }

    private fun cachePut(key: String, value: Any) {
        cache[key] = CacheEntry(System.currentTimeMillis(), value)
        // Bounded: a long session of browsing and searching must not grow memory without limit.
        if (cache.size > MAX_CACHE_ENTRIES) {
            cache.entries.sortedBy { it.value.at }.take(cache.size - MAX_CACHE_ENTRIES + CACHE_TRIM_BATCH)
                .forEach { cache.remove(it.key) }
        }
    }

    private suspend fun <T : Any> cached(key: String, ttlMs: Long, force: Boolean = false, loader: suspend () -> T): T {
        if (!force) cacheGet<T>(key, ttlMs)?.let { return it }
        // "Nothing" is never remembered: an empty list is usually a source that is having a bad moment.
        return loader().also { if ((it as? Collection<*>)?.isEmpty() != true) cachePut(key, it) }
    }

    private fun scraper(sourceId: String): BaseScraper =
        SourceRegistry[sourceId] ?: throw IOException("Unknown source: $sourceId")

    /**
     * True for a source switched off remotely (sources-config.json). Everything that picks a source by
     * itself (lists, search, Home, chapter fallbacks) asks here. A title the reader saved from such a
     * source still opens, with other sources tried first for its chapters.
     */
    private fun switchedOff(sourceId: String): Boolean = sourceId in prefs.remoteDisabledSources.value

    private fun enabledScrapers(): List<BaseScraper> {
        val enabled = prefs.enabledSources.value
        val chosen = SourceRegistry.all.filter { it.sourceId in enabled }
        // Switched-off sources sit out, unless that leaves none.
        return chosen.filterNot { switchedOff(it.sourceId) }.ifEmpty { chosen }
    }

    /** Whether the phone has a connection; without one a failure says nothing about the source. */
    @Volatile
    var isOnline: () -> Boolean = { true }

    private fun unreachable(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(6).any {
            it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.NoRouteToHostException
        }

    private val _sourceHealth = kotlinx.coroutines.flow.MutableStateFlow<Map<String, SourceHealth>>(emptyMap())
    /** How each source answered this session (Settings → Source status). */
    val sourceHealth: kotlinx.coroutines.flow.StateFlow<Map<String, SourceHealth>> = _sourceHealth

    private fun recordSource(id: String, success: Boolean, ms: Long) {
        _sourceHealth.value = _sourceHealth.value + (id to (_sourceHealth.value[id] ?: SourceHealth()).record(success, ms))
    }

    /** Sources that will be queried for [filters]: one explicit source, or every enabled one that supports them. */
    fun sourcesFor(filters: SearchFilters, sourceId: String?): List<BaseScraper> {
        val base = if (sourceId != null) listOfNotNull(SourceRegistry[sourceId]) else enabledScrapers()
        return base.filter { it.supports(filters) }
    }

    // --- Multi-source aggregation ---------------------------------------------------------------

    /**
     * Queries [targets] concurrently. Each source gets its own time budget, and a partial result is
     * emitted as soon as any source answers, so one slow or dead site never blocks the screen.
     */
    private fun gather(
        cacheKey: String,
        ttlMs: Long,
        force: Boolean,
        targets: List<BaseScraper>,
        singleSource: Boolean,
        block: suspend (BaseScraper) -> List<Manga>
    ): Flow<SourceResults> = channelFlow {
        if (!force) {
            cacheGet<List<Manga>>(cacheKey, ttlMs)?.let {
                send(SourceResults(it, 0, emptyList(), cacheGet<List<String>>("$cacheKey#sources", ttlMs).orEmpty()))
                return@channelFlow
            }
        }
        if (targets.isEmpty()) {
            send(SourceResults(emptyList(), 0, listOf("No enabled source supports this combination of filters")))
            return@channelFlow
        }

        val now = System.currentTimeMillis()
        val healthy = if (singleSource) targets else targets.filter { (cooldown[it.sourceId] ?: 0L) < now }.ifEmpty { targets }
        val budget = if (singleSource) SINGLE_SOURCE_TIMEOUT_MS else MULTI_SOURCE_TIMEOUT_MS

        val lock = Mutex()
        val answered = LinkedHashMap<String, List<Manga>>()
        val failures = ArrayList<String>()
        var pending = healthy.size
        var unreached = 0
        send(SourceResults(emptyList(), pending, emptyList()))

        for (source in healthy) {
            launch {
                val startedAt = System.currentTimeMillis()
                val outcome: Result<List<Manga>> = try {
                    Result.success(withTimeout(budget) { block(source) })
                } catch (e: TimeoutCancellationException) {
                    Result.failure(IOException("timed out"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }

                val offline = outcome.isFailure && !isOnline()
                if (!offline) recordSource(source.sourceId, outcome.isSuccess, System.currentTimeMillis() - startedAt)
                lock.withLock {
                    pending--
                    outcome.onSuccess {
                        answered[source.sourceId] = it
                        cooldown.remove(source.sourceId)
                    }.onFailure {
                        failures += com.mangapill.app.data.ErrorText.describe(it)
                        // Failed requests were reported where they failed; this catches the rest
                        // (pages that no longer parse, sources that time out).
                        if (it !is ScraperException) {
                            com.mangapill.app.data.ErrorReporter.report("source", "${source.sourceName}: ${it.message ?: it.javaClass.simpleName}", it, mapOf("source" to source.sourceId))
                        }
                        if (unreachable(it)) unreached++
                        if (!singleSource && !offline) cooldown[source.sourceId] = System.currentTimeMillis() + COOLDOWN_MS
                    }
                    // Not one source could be reached: that is the connection. Skipping them all would
                    // leave the app empty for minutes after it comes back.
                    if (unreached == healthy.size) healthy.forEach { cooldown.remove(it.sourceId) }
                    val merged = interleave(healthy.mapNotNull { answered[it.sourceId] })
                    send(SourceResults(merged, pending, failures.toList(), answered.keys.toList()))
                    if (pending == 0 && answered.isNotEmpty()) {
                        // A partial answer (a source failed or timed out) is shown but not cached, so the
                        // next identical search asks again instead of repeating the gap for minutes.
                        if (failures.isEmpty() && merged.isNotEmpty()) {
                            cachePut("$cacheKey#sources", answered.keys.toList())
                            cachePut(cacheKey, merged)
                        }
                        persist(merged)
                    }
                }
            }
        }
    }

    private fun interleave(lists: List<List<Manga>>): List<Manga> = interleaveSources(lists)

    private fun normalize(title: String) = normalizeTitle(title)

    private fun modeKey(sourceId: String?) = sourceId ?: ("all[" + prefs.enabledSources.value.sorted().joinToString(",") + "]")

    fun searchStream(filters: SearchFilters, sourceId: String? = null): Flow<SourceResults> {
        val f = filters.copy(query = filters.query.trim())
        val key = "search:${modeKey(sourceId)}:${f.query.lowercase()}:${f.type}:${f.status}:${f.genre}"
        return gather(key, 5 * 60_000L, false, sourcesFor(f, sourceId), sourceId != null) { it.search(f) }
    }

    /**
     * Further results of the search for [filters]: page [pages]\[id] of each source in it. A failed
     * page does not put its source on the cooldown: the source did answer the search itself.
     */
    suspend fun searchMore(filters: SearchFilters, pages: Map<String, Int>): MorePages = coroutineScope {
        val f = filters.copy(query = filters.query.trim())
        val asked = pages.mapNotNull { (id, page) -> SourceRegistry[id]?.let { it to page } }
        val budget = if (asked.size == 1) SINGLE_SOURCE_TIMEOUT_MS else MULTI_SOURCE_TIMEOUT_MS
        val outcomes = asked.map { (source, page) ->
            async {
                val startedAt = System.currentTimeMillis()
                val outcome: Result<List<Manga>> = try {
                    Result.success(withTimeout(budget) { source.searchPage(f, page) })
                } catch (e: TimeoutCancellationException) {
                    Result.failure(IOException("timed out"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (outcome.isSuccess || isOnline()) {
                    recordSource(source.sourceId, outcome.isSuccess, System.currentTimeMillis() - startedAt)
                }
                source to outcome
            }
        }.awaitAll()
        val found = LinkedHashMap<String, List<Manga>>()
        val failures = ArrayList<String>()
        for ((source, outcome) in outcomes) {
            outcome.onSuccess { found[source.sourceId] = it }.onFailure {
                failures += com.mangapill.app.data.ErrorText.describe(it)
                if (it !is ScraperException) {
                    com.mangapill.app.data.ErrorReporter.report("source", "${source.sourceName}: ${it.message ?: it.javaClass.simpleName}", it, mapOf("source" to source.sourceId))
                }
            }
        }
        persist(interleave(found.values.toList()))
        MorePages(found, failures)
    }

    fun trendingStream(sourceId: String? = null, force: Boolean = false): Flow<SourceResults> =
        gather("trending:${modeKey(sourceId)}", 10 * 60_000L, force, sourcesFor(SearchFilters(), sourceId), sourceId != null) {
            it.getPopular()
        }

    fun latestStream(sourceId: String? = null, force: Boolean = false): Flow<SourceResults> =
        gather("latest:${modeKey(sourceId)}", 10 * 60_000L, force, sourcesFor(SearchFilters(), sourceId), sourceId != null) {
            it.getLatestUpdates()
        }

    suspend fun hiddenGems(sourceId: String? = null): List<Manga> {
        val targets = sourcesFor(SearchFilters(), sourceId).filter { it.supportsHiddenGems }
        if (targets.isEmpty()) return emptyList()
        return gather("gems:${modeKey(sourceId)}", 30 * 60_000L, false, targets, sourceId != null) { it.getHiddenGems() }
            .last().items
    }

    /**
     * "Because you read X": weights genres by how recently they were read, then finds unread titles
     * in the strongest genre of the most recent title that has genre data.
     */
    suspend fun becauseYouRead(sourceId: String? = null): Recommendation? {
        val rows = db.historyDao().getHistoryRows().first()
        if (rows.isEmpty()) return null

        // Weighted by how far each series was read and how recently (Taste), not just list order.
        val now = System.currentTimeMillis()
        val weighted = rows.take(20).map { it to Taste.readWeight(it.chapterNumber, it.lastReadAt, now) }
        val affinity = HashMap<String, Double>()
        weighted.forEach { (row, w) -> genresOf(row.manga).forEach { g -> affinity[g] = (affinity[g] ?: 0.0) + w } }
        val readKeys = rows.map { it.manga.id }.toSet()
        val readTitles = rows.map { normalize(it.manga.title) }.toSet()

        // The series that say most about taste first (a binge last week before one opened once).
        for ((row, _) in weighted.sortedByDescending { it.second }.take(5)) {
            val genre = genresOf(row.manga).maxByOrNull { affinity[it] ?: 0.0 } ?: continue
            val skipped = prefs.notInterested.value
            val items = searchStream(SearchFilters(genre = genre), sourceId).last().items
                .filter { it.key !in readKeys && it.key !in skipped && normalize(it.title) !in readTitles }
            if (items.isNotEmpty()) {
                return Recommendation(row.manga.toManga(), Genres.bySlug(genre)?.name ?: genre, items.take(15))
            }
        }
        return null
    }

    /**
     * Series the reader follows (library and recent reading) with chapters out since they caught up,
     * newest reading first. Uses the cached chapter lists; at most [limit] series are checked.
     */
    suspend fun newChapters(limit: Int = 12): List<Pair<Manga, Int>> = newChaptersLock.withLock {
        val rows = db.historyDao().getHistoryRows().first()
        // The furthest chapter opened, not the place to resume: rereading an old chapter must not
        // hide the new ones.
        val furthest = db.historyDao().getFurthestChapters().associate { it.mangaId to it.chapterNumber }
        val readUpTo = rows.associate { it.manga.id to maxOf(it.chapterNumber, furthest[it.manga.id] ?: 0f) }
        val library = db.bookmarkDao().getBookmarkedMangas().first().map { it.toManga() }
        val dropped = db.bookmarkDao().getAllBookmarks().filter { it.status == BookmarkStatus.DROPPED.name }.map { it.mangaId }.toSet()
        val followed = dedupeSeries((rows.map { it.manga.toManga() } + library).distinctBy { it.key }, { it }, { 0L })
            .filter { it.key in readUpTo && it.key !in dropped && it.sourceId != LocalScraper.ID }.take(limit)
        val marks = prefs.chapterMarks().toMutableMap()
        val found = ArrayList<Pair<Manga, Int>>()
        for (m in followed) {
            val chapters = runCatching { getChapterList(m.sourceId, m.id) }.getOrNull() ?: continue
            val latest = chapters.maxOfOrNull { it.chapterNumber } ?: continue
            val (count, mark) = Taste.newChapters(readUpTo[m.key] ?: 0f, latest, marks[m.key])
            // Moved to the end: when the list is full, the series checked longest ago makes room.
            marks.remove(m.key)
            marks[m.key] = mark
            if (count > 0) found += m to count
        }
        prefs.setChapterMarks(marks)
        found
    }

    /** Start-up and pull-to-refresh can both check: two runs would overwrite each other's marks. */
    private val newChaptersLock = Mutex()

    /** Genre slugs the reader reads most (weighted by Taste), strongest first; empty without history. */
    suspend fun favouriteGenres(limit: Int = 3): List<String> {
        val rows = db.historyDao().getHistoryRows().first()
        val now = System.currentTimeMillis()
        val fromHistory = Taste.genreAffinity(rows.take(20).map { genresOf(it.manga) to Taste.readWeight(it.chapterNumber, it.lastReadAt, now) }, limit)
        // Before there is any history, the genres picked on first launch stand in.
        return fromHistory.ifEmpty { prefs.pickedGenres.value.take(limit) }
    }

    private fun genresOf(entity: MangaEntity): List<String> =
        entity.genresCsv.split(',').mapNotNull { Genres.match(it)?.slug }.distinct()

    // --- Single-title operations ----------------------------------------------------------------

    suspend fun getMangaDetails(sourceId: String, mangaId: String): Manga {
        // Imported files are read fresh each time: they change when the reader adds or deletes books.
        if (sourceId == LocalScraper.ID) return scraper(sourceId).getMangaDetails(mangaId)
        return try {
            val details = cached("details:$sourceId:$mangaId", 30 * 60_000L) { scraper(sourceId).getMangaDetails(mangaId) }
            // Keep the cover we already know if the details page did not expose one.
            val known = db.mangaDao().getMangaById("$sourceId:$mangaId")
            val merged = if (details.coverImage.isBlank() && known != null) details.copy(coverImage = known.coverImage) else details
            // Fresh details are still good if the local copy cannot be written.
            persist(listOf(merged))
            merged
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline / blocked: fall back to whatever we cached last time.
            db.mangaDao().getMangaById("$sourceId:$mangaId")?.toManga() ?: throw e
        }
    }

    /**
     * A title's chapters. When its own source lists none (MangaDex has no chapters for licensed
     * titles), the list comes from the same title on another source; those chapters carry that
     * source in their id ([MIRROR_PREFIX]) and open there.
     */
    suspend fun getChapterList(sourceId: String, mangaId: String, force: Boolean = false): List<Chapter> =
        // Never looked up on other sources: the name of the reader's file stays on the phone.
        if (sourceId == LocalScraper.ID) {
            scraper(sourceId).getChapterList(mangaId).also { cachePut("chapters:$sourceId:$mangaId", it) }
        } else uniqueChapters(
            try {
                onlineChapterList(sourceId, mangaId, force)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline / blocked: a title with downloaded chapters still lists them.
                downloads?.savedChapterList(sourceId, mangaId) ?: throw e
            }
        )

    private suspend fun onlineChapterList(sourceId: String, mangaId: String, force: Boolean): List<Chapter> =
        cached("chapters:$sourceId:$mangaId", 10 * 60_000L, force) {
            val own = try {
                Result.success(scraper(sourceId).getChapterList(mangaId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            val list = own.getOrNull().orEmpty()
            if (list.isNotEmpty()) return@cached list
            mirrorChapterList(sourceId, mangaId) ?: own.getOrThrow()
        }

    /** The title as saved on this device, without asking its source; null when it was never seen. */
    suspend fun savedManga(sourceId: String, mangaId: String): Manga? =
        db.mangaDao().getMangaById(key(sourceId, mangaId))?.toManga()

    /**
     * The chapter list fetched earlier in this session, however old: shown at once when a screen is
     * opened again, while [getChapterList] checks for a newer one.
     */
    fun recentChapterList(sourceId: String, mangaId: String): List<Chapter> {
        @Suppress("UNCHECKED_CAST")
        return uniqueChapters(cache["chapters:$sourceId:$mangaId"]?.value as? List<Chapter> ?: emptyList())
    }

    /**
     * The chapter a "Read" button opens: the one being read, the next one when that is finished, or
     * the first. Null when the title has no chapters; throws when the list cannot be loaded.
     */
    suspend fun chapterToRead(sourceId: String, mangaId: String): Chapter? =
        resumeTarget(getChapterList(sourceId, mangaId), seriesProgress(sourceId, mangaId).first())?.chapter

    /** The chapters a source itself lists (no fallback), for looking a title up elsewhere. */
    internal suspend fun ownChapterList(sourceId: String, mangaId: String): List<Chapter> =
        cached("own-chapters:$sourceId:$mangaId", 10 * 60_000L) { scraper(sourceId).getChapterList(mangaId) }

    private suspend fun mirrorChapterList(sourceId: String, mangaId: String): List<Chapter>? {
        val (src, id) = findMirror(sourceId, mangaId) { s, m -> ownChapterList(s, m).isNotEmpty() } ?: return null
        val chapters = runCatching { ownChapterList(src, id) }.getOrNull().orEmpty()
        if (chapters.isEmpty()) return null
        return chapters.map { it.copy(id = "$MIRROR_PREFIX$src|${it.id}", mangaId = mangaId) }
    }

    // --- Home rails (MangaDex) ---------------------------------------------------------------------

    /**
     * One home-screen rail, straight from the MangaDex API (cached for 20 minutes). Offline it shows
     * what the same rail showed last; a rail that never loaded fails rather than show other titles.
     */
    suspend fun homeRail(rail: HomeRail, force: Boolean = false): List<Manga> =
        try {
            cached("home:${rail.name}", 20 * 60_000L, force) {
                val dex = (SourceRegistry["mangadex"] as? MangaDexScraper)?.takeIf { !switchedOff(it.sourceId) } ?: throw ScraperException("MangaDex is not available")
                interleaveSources(listOf(dex.list(rail.query(), rail.limit))).also {
                    persist(it)
                    if (it.isNotEmpty()) prefs.saveRail(rail.name, encodeRail(it))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            decodeRail(prefs.savedRail(rail.name)).ifEmpty { throw e }
        }

    /** [force]: ask for new page addresses even when the last ones are remembered (they expire). */
    suspend fun getChapterPages(sourceId: String, chapterId: String, force: Boolean = false): List<PageImage> =
        cached("pages:$sourceId:$chapterId", SourceRegistry[sourceId]?.pageUrlTtlMs ?: 0L, force) {
            val pages = scraper(sourceId).getChapterPages(chapterId)
            if (pages.isEmpty()) throw ScraperException("This chapter has no pages")
            // The page number is the reader's list key: a repeated one would close the app.
            pages.distinctBy { it.pageNumber }
        }

    /** Saves a chapter for offline reading (see [ChapterDownloads]); progress shows up in `downloads.states`. */
    fun downloadChapter(sourceId: String, mangaId: String, chapter: Chapter, chapters: List<Chapter>) =
        downloadChapters(sourceId, mangaId, listOf(chapter), chapters)

    fun downloadChapters(sourceId: String, mangaId: String, wanted: List<Chapter>, chapters: List<Chapter>) {
        if (sourceId == LocalScraper.ID) return
        downloads?.downloadAll(sourceId, mangaId, wanted.map { DownloadRequest(it) }, chapters)
    }

    init {
        local?.let { files ->
            SourceRegistry.setLocal(LocalScraper(files))
            files.onChanged = {
                onLibraryChanged?.invoke()
                onHistoryChanged?.invoke()
            }
        }
        // Also how a queue saved before the app was closed finds its pages again.
        downloads?.loader = { sourceId, mangaId, chapter ->
            loadChapter(sourceId, mangaId, chapter.id, chapter.chapterNumber).pages
        }
    }

    /** The downloaded and queued titles with what is known about each. */
    suspend fun downloadedTitles(): List<Pair<DownloadedTitle, Manga?>> = withContext(Dispatchers.IO) {
        val downloads = downloads ?: return@withContext emptyList()
        val known = db.mangaDao().getAllMangas().associateBy { it.id }
        val sourceIds = SourceRegistry.all.map { it.sourceId }
        downloads.titles(known.keys, sourceIds)
            .map { title -> title to known["${title.sourceId}:${title.mangaId}"]?.toManga() }
            .sortedBy { it.second?.title?.lowercase() ?: "\uFFFF" }
    }

    /** Title (sourceId:mangaId) -> where its chapters were last found on another source. */
    private val mirrors = ConcurrentHashMap<String, Pair<String, String>>()

    /**
     * The pages of a chapter, from the title's own source when it serves them, otherwise from another
     * source that has the same title and chapter number. Catalogue-only sources (Comick) always go
     * to another source; a source that fails or has no pages for the chapter does too. [force] asks
     * for new page addresses (a page that failed to load may have an expired one).
     */
    suspend fun loadChapter(sourceId: String, mangaId: String, chapterId: String, chapterNumber: Float, force: Boolean = false): ChapterPages {
        if (sourceId == LocalScraper.ID) return ChapterPages(getChapterPages(sourceId, chapterId))
        // A downloaded chapter is read from the device, with or without a connection.
        downloads?.let { saved -> withContext(Dispatchers.IO) { saved.localPages(sourceId, mangaId, chapterId) } }
            ?.let { return ChapterPages(it) }
        val failure: Exception
        if (chapterId.startsWith(MIRROR_PREFIX)) {
            // A chapter from a borrowed chapter list (see getChapterList): open it where it came from,
            // or on a third source when that one does not serve it.
            val rest = chapterId.removePrefix(MIRROR_PREFIX)
            val src = rest.substringBefore('|')
            val error = if (switchedOff(src)) ScraperException("${SourceRegistry.name(src)} is switched off for now") else try {
                return ChapterPages(getChapterPages(src, rest.substringAfter('|'), force), servedBy = SourceRegistry.name(src))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            mirrorPages(sourceId, mangaId, chapterNumber, force, failed = src)?.let { return it }
            failure = error
        } else {
            val own = SourceRegistry[sourceId]
            val mirrorFirst = switchedOff(sourceId)
            if (mirrorFirst) mirrorPages(sourceId, mangaId, chapterNumber, force)?.let { return it }
            var ownError: Exception? = null
            if (own == null || own.hostsPages) {
                try {
                    return ChapterPages(getChapterPages(sourceId, chapterId, force))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ownError = e
                }
            }
            if (!mirrorFirst) mirrorPages(sourceId, mangaId, chapterNumber, force)?.let { return it }
            failure = when {
                own != null && !own.hostsPages -> ScraperException(
                    "Chapter ${formatNumber(chapterNumber)} of this title can't be read here yet."
                )
                else -> ownError ?: ScraperException("This chapter has no pages")
            }
        }
        com.mangapill.app.data.ErrorReporter.report(
            "source", "Chapter could not be opened: ${failure.message}", failure,
            mapOf("source" to sourceId, "manga" to mangaId, "chapter" to chapterNumber)
        )
        throw failure
    }

    /** [failed]: a source already tried for this chapter. */
    private suspend fun mirrorPages(sourceId: String, mangaId: String, number: Float, force: Boolean, failed: String? = null): ChapterPages? {
        // The source that worked for the previous chapter usually has this one too.
        knownMirror(sourceId, mangaId, failed)?.let { (src, id) -> pagesOn(src, id, number, force)?.let { return it } }

        val (src, id) = findMirror(sourceId, mangaId, failed) { s, m -> pagesOn(s, m, number, force) != null } ?: return null
        return pagesOn(src, id, number)
    }

    private fun knownMirror(sourceId: String, mangaId: String, failed: String?): Pair<String, String>? =
        mirrors["$sourceId:$mangaId"]?.takeIf { it.first != failed && !switchedOff(it.first) }

    /**
     * The same title on another source that passes [accept] (has the chapter, has chapters...):
     * the one used last time if it still passes, otherwise the best match among the sources that
     * serve pages, searched in parallel by the title and its alternative names.
     */
    private suspend fun findMirror(
        sourceId: String,
        mangaId: String,
        failed: String? = null,
        accept: suspend (sourceId: String, mangaId: String) -> Boolean
    ): Pair<String, String>? {
        val titleKey = "$sourceId:$mangaId"
        knownMirror(sourceId, mangaId, failed)?.let { known -> if (attempt { accept(known.first, known.second) } == true) return known }

        val seed = attempt { getMangaDetails(sourceId, mangaId) } ?: return null
        val keys = ChapterMirror.titleKeys(seed)
        val queries = ChapterMirror.queries(seed)
        if (keys.isEmpty() || queries.isEmpty()) return null

        val matches = coroutineScope {
            mirrorCandidates(exclude = sourceId).filter { it.sourceId != failed }.map { source ->
                async {
                    withTimeoutOrNull(MIRROR_SEARCH_TIMEOUT_MS) {
                        for (q in queries) {
                            val hits = attempt { source.search(SearchFilters(q)) }.orEmpty()
                            ChapterMirror.bestMatch(hits, keys)?.let { return@withTimeoutOrNull Triple(source, it.first, it.second) }
                        }
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        // Best match first; equal scores keep the candidate order (enabled sources first).
        for ((source, manga, _) in matches.sortedByDescending { it.third }) {
            if (attempt { accept(source.sourceId, manga.id) } != true) continue
            mirrors[titleKey] = source.sourceId to manga.id
            return source.sourceId to manga.id
        }
        return null
    }

    /** What [block] found, or null when the source failed. A cancelled caller still stops here. */
    private suspend inline fun <T> attempt(block: () -> T): T? =
        runCatching(block).onFailure { currentCoroutineContext().ensureActive() }.getOrNull()

    private suspend fun pagesOn(sourceId: String, mangaId: String, number: Float, force: Boolean = false): ChapterPages? = try {
        val chapter = ChapterMirror.sameChapter(ownChapterList(sourceId, mangaId), number)
        chapter?.let { ChapterPages(getChapterPages(sourceId, it.id, force), servedBy = SourceRegistry.name(sourceId)) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The other sources a series can be moved to (see SourceMove.kt). */
    internal fun moveTargets(sourceId: String): List<BaseScraper> =
        if (sourceId == LocalScraper.ID) emptyList() else mirrorCandidates(exclude = sourceId)

    /** Sources that serve pages: the enabled ones first, then the stable built-ins that are switched off. */
    private fun mirrorCandidates(exclude: String): List<BaseScraper> {
        val enabled = enabledScrapers()
        val stable = SourceRegistry.builtIn.filter { !it.isExperimental }
        return (enabled + stable).distinctBy { it.sourceId }
            .filter { it.sourceId != exclude && it.hostsPages && !switchedOff(it.sourceId) }
            .filter { (cooldown[it.sourceId] ?: 0L) < System.currentTimeMillis() }
    }

    private fun formatNumber(n: Float): String = if (n % 1f == 0f) n.toInt().toString() else n.toString()

    private suspend fun persist(mangas: List<Manga>) {
        runCatching { store(mangas) }
    }

    /**
     * Saves titles for offline use. A list entry often carries only a name and a cover: what is
     * already known about the title (synopsis, genres, rating...) is kept where the new copy has nothing.
     */
    internal suspend fun store(mangas: List<Manga>) = db.withTransaction {
        val known = mangas.map { it.key }.distinct().chunked(500).flatMap { db.mangaDao().getMangasByIds(it) }.associateBy { it.id }
        db.mangaDao().insertMangas(mangas.map { it.toEntity().completedBy(known[it.key]) })
    }

    private fun MangaEntity.completedBy(known: MangaEntity?): MangaEntity {
        if (known == null) return this
        // A bare list entry has no status of its own, only the default one.
        val bare = synopsis.isBlank() && genresCsv.isBlank()
        return copy(
            title = title.ifBlank { known.title },
            slug = slug.ifBlank { known.slug },
            coverImage = coverImage.ifBlank { known.coverImage },
            synopsis = synopsis.ifBlank { known.synopsis },
            status = if (bare || status == MangaStatus.UNKNOWN.name) known.status else status,
            rating = if (rating > 0f) rating else known.rating,
            genresCsv = genresCsv.ifBlank { known.genresCsv },
            latestChapterNumber = if (latestChapterNumber > 0f) latestChapterNumber else known.latestChapterNumber
        )
    }

    /**
     * Forgets titles that were only passed by in a list, once a day: those not seen for a month that
     * are not in history, My List or the downloads.
     */
    suspend fun removeOldTitles(now: Long = System.currentTimeMillis()) {
        if (now - prefs.titlesCleanedAt < DAY_MS) return
        runCatching {
            val before = now - KEEP_TITLES_MS
            val old = db.mangaDao().getUnusedMangas(before)
                // Imported titles stay as long as their files do.
                .filter { it.sourceId != LocalScraper.ID }
                .filter { downloads?.savedChapterList(it.sourceId, it.id.removePrefix("${it.sourceId}:")) == null }
            old.map { it.id }.chunked(500).forEach { db.mangaDao().deleteUnusedMangas(it, before) }
            prefs.titlesCleanedAt = now
        }
    }

    // --- Reading history ------------------------------------------------------------------------

    fun getReadingHistory(sourceId: String, mangaId: String): Flow<ReadingHistory?> =
        db.historyDao().getHistoryForManga(key(sourceId, mangaId)).map { it?.toModel(mangaId) }

    suspend fun getReadingHistoryOnce(sourceId: String, mangaId: String): ReadingHistory? =
        db.historyDao().getHistoryOnce(key(sourceId, mangaId))?.toModel(mangaId)

    /** Everything known about what was read of a series: the place to resume and each chapter's progress. */
    fun seriesProgress(sourceId: String, mangaId: String): Flow<SeriesProgress> {
        val k = key(sourceId, mangaId)
        val dao = db.historyDao()
        return combine(dao.getHistoryForManga(k), dao.getChapterProgress(k), dao.getReadMark(k)) { place, chapters, mark ->
            SeriesProgress(place?.toModel(mangaId), chapters.map { it.toModel() }, mark?.readBelow)
        }
    }

    /** The page (1-based) a chapter opens on. */
    suspend fun startPageOf(sourceId: String, mangaId: String, chapterId: String): Int {
        val k = key(sourceId, mangaId)
        val place = db.historyDao().getHistoryOnce(k)
        if (place?.chapterId == chapterId) return place.lastReadPage
        val saved = db.historyDao().getChapterProgressOnce(k, chapterId) ?: return 1
        // An older chapter that was read to its end is being read again: from the start.
        return if (saved.scrollPercentage >= FINISHED_PERCENT) 1 else saved.lastReadPage
    }

    /**
     * Runs a write to the database. These are started from the screens (a page turn, a tap on Save)
     * with nothing to catch a failure, so a full disk or a locked database would close the app;
     * losing one write is the lesser harm.
     */
    /** Called after the library, reading progress or history changed (sync to the user's account). */
    @Volatile
    var onLibraryChanged: (() -> Unit)? = null

    private suspend fun quietly(write: suspend () -> Unit) {
        try {
            write()
            onLibraryChanged?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            com.mangapill.app.data.ErrorReporter.report("library", "Not saved: ${e.message}", e)
        }
    }

    /**
     * Saves how far a chapter was read, and moves the series' place to it. Opening an earlier
     * chapter leaves the place where it was until that chapter is read to its end: a look back at
     * chapter 1 must not lose chapter 100. Not cancellable, so the last page turned before the
     * reader closes is saved too.
     */
    suspend fun saveReadingHistory(sourceId: String, history: ReadingHistory) = withContext(NonCancellable) {
        quietly {
            val k = key(sourceId, history.mangaId)
            val dao = db.historyDao()
            db.withTransaction {
                val place = dao.getHistoryOnce(k)
                // Read before progress was kept per chapter, or on another device: what came before
                // that place counts as read, as it always did.
                dao.settlePlace(k)
                val atEnd = history.scrollPercentage >= FINISHED_PERCENT
                val before = dao.getChapterProgressOnce(k, history.chapterId)
                val row = ReadingHistoryEntity(
                    mangaId = k,
                    chapterId = history.chapterId,
                    chapterNumber = history.chapterNumber,
                    lastReadPage = history.lastReadPage,
                    scrollPercentage = history.scrollPercentage,
                    lastReadAt = history.lastReadAt
                )
                dao.upsertChapterProgress(row.toChapterProgress().copy(finished = atEnd || before?.finished == true))
                val moves = place == null || atEnd || place.chapterId == history.chapterId || history.chapterNumber >= place.chapterNumber
                dao.upsertHistory(if (moves) row else place!!.copy(lastReadAt = history.lastReadAt))
            }
            onHistoryChanged?.invoke()
        }
    }

    /** Called after reading progress is saved (the home-screen widget refreshes, throttled). */
    var onHistoryChanged: (() -> Unit)? = null

    fun historyEntries(): Flow<List<HistoryEntry>> = db.historyDao().getHistoryRows().map { rows ->
        // The same series read from two sources is one entry: the one read last.
        dedupeSeries(
            rows.map { HistoryEntry(it.manga.toManga(), it.chapterId, it.chapterNumber, it.lastReadPage, it.scrollPercentage, it.lastReadAt) },
            { it.manga }, { it.lastReadAt }
        )
    }

    suspend fun clearHistory() = quietly {
        db.historyDao().clearHistory()
        onHistoryChanged?.invoke()
    }

    /**
     * Forgets one title's reading progress (the History list's remove button): every copy the list
     * shows as this one entry, or the copy from another source would take its place.
     */
    suspend fun removeFromHistory(manga: Manga) = quietly {
        copiesOf(manga, db.historyDao().getHistoryRows().first().map { it.manga }).forEach { db.historyDao().deleteHistory(it) }
        onHistoryChanged?.invoke()
    }

    /** Keys of the titles in [among] that the lists show as the same series as [manga] (see [dedupeSeries]). */
    private fun copiesOf(manga: Manga, among: List<MangaEntity>): Set<String> {
        // An imported book is never the same entry as a title on a website, whatever its name.
        if (manga.sourceId == LocalScraper.ID) return setOf(manga.key)
        val name = normalize(manga.title)
        return among.filter { it.sourceId != LocalScraper.ID && name.isNotEmpty() && normalize(it.title) == name }
            .map { it.id }.toSet() + manga.key
    }

    suspend fun clearLibrary() = quietly { db.bookmarkDao().clearBookmarks() }

    // --- Bookmarks ------------------------------------------------------------------------------

    fun isBookmarked(sourceId: String, mangaId: String): Flow<Boolean> =
        db.bookmarkDao().getBookmark(key(sourceId, mangaId)).map { it != null }

    /** The category a saved title is in; null when it is not saved. */
    fun bookmarkStatus(sourceId: String, mangaId: String): Flow<BookmarkStatus?> =
        db.bookmarkDao().getBookmark(key(sourceId, mangaId)).map { row -> row?.let { BookmarkStatus.of(it.status) } }

    /** Moves a saved title to another category, on every copy the list shows as this one entry. */
    suspend fun setBookmarkStatus(manga: Manga, status: BookmarkStatus) = quietly {
        val dao = db.bookmarkDao()
        db.withTransaction {
            copiesOf(manga, dao.getBookmarkedMangas().first()).forEach { id ->
                val saved = dao.getBookmarkOnce(id) ?: return@forEach
                // Later than the change it replaces, even if that came from a device whose clock is ahead.
                val at = maxOf(System.currentTimeMillis(), maxOf(saved.updatedAt, saved.addedAt) + 1)
                dao.upsertBookmark(saved.copy(status = status.name, updatedAt = at))
            }
        }
    }

    /** My List with each title's category, in the order and de-duplication of [bookmarkedManga]. */
    fun library(): Flow<List<LibraryEntry>> = db.bookmarkDao().getSavedRows().map { rows ->
        val ranked = rows.map { LibraryEntry(it.manga.toManga(), BookmarkStatus.of(it.category)) }
        dedupeSeries(ranked.withIndex().toList(), { it.value.manga }, { (ranked.size - it.index).toLong() }).map { it.value }
    }

    /** Followed series with chapters not read yet (see SeriesUpdates), newest find first. */
    fun newChapterUpdates(): Flow<List<SeriesUpdate>> = db.updatesDao().getPending().map { rows ->
        rows.map { row ->
            val unread = kotlin.math.ceil((row.latest - row.readUpTo).toDouble()).toInt().coerceAtLeast(1)
            SeriesUpdate(row.manga.toManga(), minOf(row.newCount, unread), row.latest, row.foundAt)
        }
    }

    suspend fun dismissUpdate(manga: Manga) = db.updatesDao().dismiss(manga.key)

    suspend fun toggleBookmark(manga: Manga) = quietly {
        val dao = db.bookmarkDao()
        val k = manga.key
        if (dao.getBookmarkOnce(k) != null) {
            // Every copy My List shows as this one entry (saved from two sources).
            copiesOf(manga, dao.getBookmarkedMangas().first()).forEach { dao.deleteBookmark(it) }
        } else {
            store(listOf(manga))
            dao.upsertBookmark(BookmarkEntity(k, BookmarkStatus.READING.name, System.currentTimeMillis()))
        }
    }

    /** My List, newest first; a series saved from two sources shows once (the one saved last). */
    fun bookmarkedManga(): Flow<List<Manga>> = db.bookmarkDao().getBookmarkedMangas().map { list ->
        // The query is ordered by when each was saved, so the earlier entry is the more recent.
        val ranked = list.map { it.toManga() }
        dedupeSeries(ranked.withIndex().toList(), { it.value }, { (ranked.size - it.index).toLong() }).map { it.value }
    }

    // --- Mapping --------------------------------------------------------------------------------

    private fun key(sourceId: String, mangaId: String) = "$sourceId:$mangaId"

    private fun ReadingHistoryEntity.toModel(rawMangaId: String) = ReadingHistory(
        mangaId = rawMangaId,
        chapterId = chapterId,
        chapterNumber = chapterNumber,
        lastReadPage = lastReadPage,
        scrollPercentage = scrollPercentage,
        lastReadAt = lastReadAt
    )

    private fun ChapterProgressEntity.toModel() =
        ChapterProgress(chapterId, chapterNumber, lastReadPage, scrollPercentage, finished, lastReadAt)

    private fun Manga.toEntity() = MangaEntity(
        id = key,
        title = title,
        slug = slug,
        coverImage = coverImage,
        synopsis = synopsis,
        status = status.name,
        rating = rating,
        genresCsv = genres.joinToString(","),
        sourceId = sourceId,
        latestChapterNumber = latestChapterNumber
    )

    private fun MangaEntity.toManga() = Manga(
        id = id.removePrefix("$sourceId:"),
        title = title,
        slug = slug,
        coverImage = coverImage,
        synopsis = synopsis,
        status = runCatching { MangaStatus.valueOf(status) }.getOrDefault(MangaStatus.UNKNOWN),
        rating = rating,
        genres = if (genresCsv.isBlank()) emptyList() else genresCsv.split(","),
        sourceId = sourceId,
        latestChapterNumber = latestChapterNumber
    )

    private companion object {
        const val MULTI_SOURCE_TIMEOUT_MS = 10_000L
        const val SINGLE_SOURCE_TIMEOUT_MS = 25_000L
        const val COOLDOWN_MS = 3 * 60_000L
        const val MIRROR_SEARCH_TIMEOUT_MS = 12_000L
        /** Chapter ids borrowed from another source: "m|<sourceId>|<chapterId>". */
        const val MIRROR_PREFIX = "m|"
        const val DAY_MS = 24L * 3600 * 1000
        const val KEEP_TITLES_MS = 30 * DAY_MS
        const val MAX_CACHE_ENTRIES = 300
        const val CACHE_TRIM_BATCH = 30
    }
}

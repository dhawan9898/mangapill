package com.mangapill.app.data.prefs

import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.ui.theme.AppTheme
import android.content.Context
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.opds.PersonalUrls
import com.mangapill.app.data.scraper.SourceRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Small user settings: OPDS servers, enabled sources, recent searches and reader preferences. */
class AppPrefs(context: Context) {
    private val sp = context.getSharedPreferences("mangapill_prefs", Context.MODE_PRIVATE)

    // Registered before the enabled set is loaded, so saved OPDS sources are recognised.
    private val _opdsServers = MutableStateFlow(
        OpdsServer.listFromJson(sp.getString(KEY_OPDS, null)).also {
            SourceRegistry.setOpdsServers(it)
            // Passwords saved by older versions are in clear text: write the list back once so they are encrypted.
            if (it.any { s -> s.password.isNotEmpty() } && sp.getString(KEY_OPDS, null)?.contains("\"password\":\"enc1:") != true) {
                sp.edit().putString(KEY_OPDS, OpdsServer.listToJson(it)).apply()
            }
        }
    )
    val opdsServers: StateFlow<List<OpdsServer>> = _opdsServers.asStateFlow()

    private val _enabledSources = MutableStateFlow(loadEnabled())
    val enabledSources: StateFlow<Set<String>> = _enabledSources.asStateFlow()

    private val _recentSearches = MutableStateFlow(loadRecents())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    /**
     * Sources are no longer picked in Settings: every stable built-in source is searched, plus the
     * user's OPDS servers. (A choice saved by an older version is ignored, so nobody is left with a
     * source switched off that they can no longer switch back on.)
     */
    private fun loadEnabled(): Set<String> =
        (SourceRegistry.builtIn.filterNot { it.isExperimental } + SourceRegistry.all.filterIsInstance<com.mangapill.app.data.scraper.OpdsScraper>())
            .map { it.sourceId }.toSet()

    /** Returns false (and changes nothing) when asked to disable the last enabled source. */
    fun setSourceEnabled(id: String, enabled: Boolean): Boolean {
        val next = if (enabled) _enabledSources.value + id else _enabledSources.value - id
        if (next.isEmpty()) return false
        _enabledSources.value = next
        sp.edit().putStringSet(KEY_ENABLED, next).apply()
        return true
    }

    /** Adds or replaces (same id) a server and enables it. */
    fun saveOpdsServer(server: OpdsServer) {
        val next = _opdsServers.value.filterNot { it.id == server.id } + server
        storeServers(next)
        setSourceEnabled(server.sourceId, true)
    }

    fun removeOpdsServer(id: String) {
        val removed = _opdsServers.value.firstOrNull { it.id == id } ?: return
        // Remembered without its sign-in, so adding it again reconnects its history and downloads.
        rememberRemoved(removed)
        storeServers(_opdsServers.value - removed)
        val nextEnabled = _enabledSources.value - removed.sourceId
        // Never leave zero sources enabled: fall back to the stable built-ins.
        val safe = nextEnabled.ifEmpty { SourceRegistry.builtIn.filterNot { it.isExperimental }.map { it.sourceId }.toSet() }
        _enabledSources.value = safe
        sp.edit().putStringSet(KEY_ENABLED, safe).apply()
    }

    /** Keeps [server] as one that was removed, so adding it again gives it the same id (see [reconnected]). */
    fun rememberRemoved(server: OpdsServer) {
        val gone = OpdsServer.listFromJson(sp.getString(KEY_OPDS_REMOVED, null)).filterNot { it.id == server.id } +
            server.copy(username = "", password = "", sealedPassword = "")
        sp.edit().putString(KEY_OPDS_REMOVED, OpdsServer.listToJson(gone.takeLast(10))).apply()
    }

    /**
     * [server] as a new entry, or under the id it had before when it was removed earlier (the same
     * catalog, even with a new key in its address): its history, My List and downloads go by that id.
     */
    fun reconnected(server: OpdsServer): OpdsServer {
        val inUse = _opdsServers.value.map { it.id }.toSet()
        // A server restored from a backup whose address held a key is remembered with the key concealed.
        val concealed = PersonalUrls.concealedRoot(server.url)
        val before = OpdsServer.listFromJson(sp.getString(KEY_OPDS_REMOVED, null))
            .lastOrNull { it.id !in inUse && (it.url.trimEnd('/') == concealed || it.sameCatalog(server.url)) } ?: return server
        if (PersonalUrls.SERVER in before.url) return server.copy(id = before.id)
        val idUrl = before.idUrl.ifEmpty { before.url }
        return server.copy(id = before.id, idUrl = if (idUrl == server.url) "" else idUrl)
    }

    private fun storeServers(list: List<OpdsServer>) {
        SourceRegistry.setOpdsServers(list)
        _opdsServers.value = list
        sp.edit().putString(KEY_OPDS, OpdsServer.listToJson(list)).apply()
    }

    private val _readerMode = MutableStateFlow(
        ReaderMode.entries.firstOrNull { it.name == sp.getString(KEY_READER_MODE, null) } ?: ReaderMode.WEBTOON
    )
    /** The reading mode last chosen; every chapter opens in it. */
    val readerMode: StateFlow<ReaderMode> = _readerMode.asStateFlow()

    fun setReaderMode(mode: ReaderMode) {
        _readerMode.value = mode
        sp.edit().putString(KEY_READER_MODE, mode.name).apply()
    }

    private val _seriesReaderModes = MutableStateFlow(loadSeriesModes())
    /** Reading mode chosen per series (manga key -> mode); a series without one uses [readerMode]. */
    val seriesReaderModes: StateFlow<Map<String, ReaderMode>> = _seriesReaderModes.asStateFlow()

    /** The reader's mode switch: remembered for this series, and the default for new ones. */
    fun setSeriesReaderMode(key: String, mode: ReaderMode) {
        val next = (_seriesReaderModes.value - key + (key to mode)).entries.toList().takeLast(300).associate { it.key to it.value }
        _seriesReaderModes.value = next
        sp.edit().putString(KEY_SERIES_MODES, next.entries.joinToString("\n") { "${it.key}=${it.value.name}" }).apply()
        setReaderMode(mode)
    }

    /** Every series follows [readerMode] again. */
    fun clearSeriesReaderModes() {
        _seriesReaderModes.value = emptyMap()
        sp.edit().remove(KEY_SERIES_MODES).apply()
    }

    private fun loadSeriesModes(): Map<String, ReaderMode> =
        sp.getString(KEY_SERIES_MODES, null)?.split('\n')?.mapNotNull { line ->
            val i = line.lastIndexOf('=')
            if (i <= 0) null else ReaderMode.entries.firstOrNull { it.name == line.substring(i + 1) }?.let { line.substring(0, i) to it }
        }?.toMap().orEmpty()

    /** Series whose chapters are listed oldest first (newest first is the default). */
    fun isOldestFirst(key: String): Boolean = key in sp.getString(KEY_OLDEST_FIRST, null).orEmpty().split('\n')

    fun setOldestFirst(key: String, on: Boolean) {
        val others = sp.getString(KEY_OLDEST_FIRST, null).orEmpty().split('\n').filter { it.isNotEmpty() && it != key }
        // Bounded: the series sorted last are kept.
        sp.edit().putString(KEY_OLDEST_FIRST, (if (on) others + key else others).takeLast(MAX_OLDEST_FIRST).joinToString("\n")).apply()
    }

    fun oldestFirstSeries(): List<String> = sp.getString(KEY_OLDEST_FIRST, null).orEmpty().split('\n').filter { it.isNotEmpty() }

    private val _checkNewChapters = MutableStateFlow(sp.getBoolean(KEY_CHECK_UPDATES, true))
    /** Look for new chapters of followed series in the background. */
    val checkNewChapters: StateFlow<Boolean> = _checkNewChapters.asStateFlow()

    fun setCheckNewChapters(on: Boolean) {
        _checkNewChapters.value = on
        sp.edit().putBoolean(KEY_CHECK_UPDATES, on).apply()
    }

    private val _notifyNewChapters = MutableStateFlow(sp.getBoolean(KEY_NOTIFY_UPDATES, true))
    /** Notify about new chapters (the system permission is needed as well). */
    val notifyNewChapters: StateFlow<Boolean> = _notifyNewChapters.asStateFlow()

    fun setNotifyNewChapters(on: Boolean) {
        _notifyNewChapters.value = on
        sp.edit().putBoolean(KEY_NOTIFY_UPDATES, on).apply()
    }

    /** When followed series were last checked for new chapters; 0 before the first check. */
    var updatesCheckedAt: Long
        get() = sp.getLong(KEY_UPDATES_CHECKED, 0L)
        set(value) = sp.edit().putLong(KEY_UPDATES_CHECKED, value).apply()

    private val _theme = MutableStateFlow(
        AppTheme.entries.firstOrNull { it.name == sp.getString(KEY_THEME, null) } ?: AppTheme.DARK
    )
    /** Settings → Appearance → Theme (the same four as AniStream and CineStream). */
    val theme: StateFlow<AppTheme> = _theme.asStateFlow()

    fun setTheme(theme: AppTheme) {
        _theme.value = theme
        sp.edit().putString(KEY_THEME, theme.name).apply()
    }

    private val _clearGlass = MutableStateFlow(sp.getBoolean(KEY_CLEAR_GLASS, false))
    /** Settings → Appearance → Transparent Glass. */
    val clearGlass: StateFlow<Boolean> = _clearGlass.asStateFlow()

    fun setClearGlass(on: Boolean) {
        _clearGlass.value = on
        sp.edit().putBoolean(KEY_CLEAR_GLASS, on).apply()
    }

    private val _keepScreenOn = MutableStateFlow(sp.getBoolean(KEY_KEEP_SCREEN_ON, true))
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    fun setKeepScreenOn(on: Boolean) {
        _keepScreenOn.value = on
        sp.edit().putBoolean(KEY_KEEP_SCREEN_ON, on).apply()
    }

    private val _tapToTurn = MutableStateFlow(sp.getBoolean(KEY_TAP_TO_TURN, true))
    /** Paged modes: tapping the left / right edge turns the page; the middle shows the controls. */
    val tapToTurn: StateFlow<Boolean> = _tapToTurn.asStateFlow()

    fun setTapToTurn(on: Boolean) {
        _tapToTurn.value = on
        sp.edit().putBoolean(KEY_TAP_TO_TURN, on).apply()
    }

    private val _reduceMotion = MutableStateFlow(sp.getBoolean(KEY_REDUCE_MOTION, false))
    /** Settings → Appearance → Reduce motion: screens change without sliding or scaling. */
    val reduceMotion: StateFlow<Boolean> = _reduceMotion.asStateFlow()

    fun setReduceMotion(on: Boolean) {
        _reduceMotion.value = on
        sp.edit().putBoolean(KEY_REDUCE_MOTION, on).apply()
    }

    private val _peekTipSeen = MutableStateFlow(sp.getBoolean(KEY_PEEK_TIP, false))
    /** The "press and hold a cover" hint on Home has been dismissed or is no longer needed. */
    val peekTipSeen: StateFlow<Boolean> = _peekTipSeen.asStateFlow()

    fun markPeekTipSeen() {
        _peekTipSeen.value = true
        sp.edit().putBoolean(KEY_PEEK_TIP, true).apply()
    }

    private val _notInterested = MutableStateFlow(sp.getStringSet(KEY_NOT_INTERESTED, null)?.toSet().orEmpty())
    /** Manga keys the reader asked never to be suggested ("Not interested" in the quick look). */
    val notInterested: StateFlow<Set<String>> = _notInterested.asStateFlow()

    fun addNotInterested(key: String) {
        if (key.isBlank()) return
        val next = (_notInterested.value + key).toList().takeLast(MAX_NOT_INTERESTED).toSet()
        _notInterested.value = next
        sp.edit().putStringSet(KEY_NOT_INTERESTED, HashSet(next)).apply()
    }

    fun clearNotInterested() {
        _notInterested.value = emptySet()
        sp.edit().remove(KEY_NOT_INTERESTED).apply()
    }

    private val _pickedGenres = MutableStateFlow(
        sp.getString(KEY_PICKED_GENRES, null)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    )
    /** Genres picked on first launch: they lead Home until the reading history takes over. */
    val pickedGenres: StateFlow<List<String>> = _pickedGenres.asStateFlow()

    fun setPickedGenres(slugs: List<String>) {
        val clean = slugs.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(8)
        _pickedGenres.value = clean
        sp.edit().putString(KEY_PICKED_GENRES, clean.joinToString(",")).apply()
    }

    /** True once the first-launch genre question was answered or skipped. */
    val onboardingDone: Boolean get() = sp.getBoolean(KEY_ONBOARDED, false)

    fun markOnboardingDone() {
        sp.edit().putBoolean(KEY_ONBOARDED, true).apply()
    }

    /** Newest chapter seen per series (key -> chapter), for New chapters. */
    fun chapterMarks(): Map<String, Float> =
        sp.getString(KEY_CHAPTER_MARKS, null)?.split('\n')?.mapNotNull { line ->
            val i = line.lastIndexOf('=')
            if (i <= 0) null else line.substring(i + 1).toFloatOrNull()?.let { line.substring(0, i) to it }
        }?.toMap().orEmpty()

    fun setChapterMarks(marks: Map<String, Float>) {
        sp.edit().putString(KEY_CHAPTER_MARKS, marks.entries.toList().takeLast(200).joinToString("\n") { "${it.key}=${it.value}" }).apply()
    }

    // Its own file: a rail is rewritten often and is much larger than a setting.
    private val rails = context.getSharedPreferences("mangapill_rails", Context.MODE_PRIVATE)

    /** What a Home rail showed last, for when it cannot load (see HomeRails.kt). */
    fun savedRail(name: String): String? = rails.getString(name, null)

    fun saveRail(name: String, json: String) = rails.edit().putString(name, json).apply()

    /** When titles nobody follows were last removed from the database. */
    var titlesCleanedAt: Long
        get() = sp.getLong(KEY_TITLES_CLEANED, 0L)
        set(value) = sp.edit().putLong(KEY_TITLES_CLEANED, value).apply()

    private val _remoteDisabled = MutableStateFlow(sp.getStringSet(KEY_REMOTE_DISABLED, null)?.toSet().orEmpty())
    /** Sources switched off remotely (sources-config.json in the repository), so a broken one can be skipped without a release. */
    val remoteDisabledSources: StateFlow<Set<String>> = _remoteDisabled.asStateFlow()
    val remoteConfigFetchedAt: Long get() = sp.getLong(KEY_REMOTE_FETCHED, 0L)

    fun setRemoteDisabledSources(ids: Set<String>) {
        _remoteDisabled.value = ids
        sp.edit().putStringSet(KEY_REMOTE_DISABLED, HashSet(ids)).putLong(KEY_REMOTE_FETCHED, System.currentTimeMillis()).apply()
    }

    private fun loadRecents(): List<String> =
        sp.getString(KEY_RECENTS, null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

    fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.length < 2) return
        val next = (listOf(q) + _recentSearches.value.filterNot { it.equals(q, ignoreCase = true) }).take(MAX_RECENTS)
        _recentSearches.value = next
        sp.edit().putString(KEY_RECENTS, next.joinToString("\n")).apply()
    }

    fun clearRecentSearches() {
        _recentSearches.value = emptyList()
        sp.edit().remove(KEY_RECENTS).apply()
    }

    private companion object {
        const val KEY_ENABLED = "enabled_sources"
        const val KEY_RECENTS = "recent_searches"
        const val KEY_OPDS = "opds_servers"
        const val KEY_OPDS_REMOVED = "opds_servers_removed"
        const val KEY_READER_MODE = "reader_mode"
        const val KEY_THEME = "theme"
        const val KEY_CLEAR_GLASS = "clear_glass"
        const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        const val KEY_TAP_TO_TURN = "tap_to_turn"
        const val KEY_REDUCE_MOTION = "reduce_motion"
        const val KEY_NOT_INTERESTED = "not_interested"
        const val KEY_PICKED_GENRES = "picked_genres"
        const val KEY_ONBOARDED = "onboarded"
        const val KEY_CHAPTER_MARKS = "chapter_marks"
        const val KEY_SERIES_MODES = "series_reader_modes"
        const val KEY_PEEK_TIP = "peek_tip_seen"
        const val KEY_OLDEST_FIRST = "series_oldest_first"
        const val MAX_OLDEST_FIRST = 500
        const val KEY_REMOTE_DISABLED = "remote_disabled_sources"
        const val KEY_REMOTE_FETCHED = "remote_config_fetched_at"
        const val KEY_CHECK_UPDATES = "check_new_chapters"
        const val KEY_NOTIFY_UPDATES = "notify_new_chapters"
        const val KEY_UPDATES_CHECKED = "updates_checked_at"
        const val KEY_TITLES_CLEANED = "titles_cleaned_at"
        const val MAX_NOT_INTERESTED = 400
        const val MAX_RECENTS = 8
    }
}

package com.mangapill.app.data.backup

import androidx.room.withTransaction
import com.mangapill.app.data.download.DownloadSettings
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.ChapterProgressEntity
import com.mangapill.app.data.local.ReadMarkEntity
import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.opds.PersonalUrls
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.arriveAt
import com.mangapill.app.data.repository.settlePlace
import com.mangapill.app.data.repository.toChapterProgress
import com.mangapill.app.data.scraper.LocalScraper
import com.mangapill.app.data.sync.LibrarySync
import com.mangapill.app.data.sync.LibrarySync.toBookmark
import com.mangapill.app.data.sync.LibrarySync.toHistory
import com.mangapill.app.data.sync.LibrarySync.toJson
import com.mangapill.app.data.sync.LibrarySync.toManga
import com.mangapill.app.ui.screens.reader.PageFit
import com.mangapill.app.ui.screens.reader.ReaderPrefs
import com.mangapill.app.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Why a file cannot be restored, in words for the reader. */
class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** What a restore brought in. [serversToAdd] could not be restored without their sign-in or address. */
data class RestoreResult(val saved: Int, val history: Int, val serversToAdd: List<String>)

/**
 * The library, reading progress and settings as one file.
 *
 * No password, user name or sign-in token is written. Titles of personal servers are identified by
 * address, which can hold a private key, so addresses are concealed as they are for sync
 * ([PersonalUrls]); a server whose address holds a key is listed by name only. Imported files are left
 * out, with their progress: the file cannot bring the books back.
 */
class Backup(
    private val db: AppDatabase,
    private val prefs: AppPrefs,
    private val downloads: DownloadSettings? = null,
    private val reader: ReaderPrefs? = null
) {
    suspend fun export(now: Long = System.currentTimeMillis()): String {
        val history = ArrayList<JSONObject>()
        val bookmarks = ArrayList<JSONObject>()
        val progress = ArrayList<ChapterProgressEntity>()
        val marks = ArrayList<ReadMarkEntity>()
        val titles = ArrayList<JSONObject>()
        // One transaction: the file is the library as it was at one moment.
        db.withTransaction {
            val h = db.historyDao().getAllHistory().filterNot { LocalScraper.isLocalKey(it.mangaId) }
            val b = db.bookmarkDao().getAllBookmarks().filterNot { LocalScraper.isLocalKey(it.mangaId) }
            h.forEach { history += it.toJson() }
            b.forEach { bookmarks += it.toJson() }
            progress += db.historyDao().getAllChapterProgress().filterNot { LocalScraper.isLocalKey(it.mangaId) }
            marks += db.historyDao().getAllReadMarks().filterNot { LocalScraper.isLocalKey(it.mangaId) }
            (h.map { it.mangaId } + b.map { it.mangaId }).distinct().chunked(500)
                .forEach { ids -> db.mangaDao().getMangasByIds(ids).forEach { titles += it.toJson() } }
        }

        for (o in history) {
            val id = o.optString("mangaId")
            o.put("chapterId", conceal(o.optString("chapterId"), id)).put("mangaId", conceal(id, id))
        }
        for (o in bookmarks) o.optString("mangaId").let { o.put("mangaId", conceal(it, it)) }
        for (o in titles) {
            val id = o.optString("id")
            if (PersonalUrls.isPersonal(id)) {
                val hidden = conceal(id, id)
                o.put("id", hidden).put("slug", hidden.substringAfter(':')).put("coverImage", "")
            }
        }
        return JSONObject()
            .put("app", APP).put("format", FORMAT).put("createdAt", now)
            .put("titles", JSONArray(titles))
            .put("bookmarks", JSONArray(bookmarks))
            .put("history", JSONArray(history))
            .put("chapterProgress", JSONArray(progress.map { p ->
                JSONObject().put("mangaId", conceal(p.mangaId, p.mangaId)).put("chapterId", conceal(p.chapterId, p.mangaId))
                    .put("chapterNumber", p.chapterNumber.toDouble()).put("lastReadPage", p.lastReadPage)
                    .put("scrollPercentage", p.scrollPercentage.toDouble()).put("finished", p.finished).put("lastReadAt", p.lastReadAt)
            }))
            .put("readMarks", JSONArray(marks.map { JSONObject().put("mangaId", conceal(it.mangaId, it.mangaId)).put("readBelow", it.readBelow.toDouble()) }))
            .put("settings", settings())
            .put("servers", JSONArray(prefs.opdsServers.value.map { server(it) }))
            .toString()
    }

    private fun conceal(id: String, mangaId: String) = LibrarySync.concealId(id, mangaId)

    private fun server(s: OpdsServer): JSONObject {
        val out = JSONObject().put("id", s.id).put("name", s.name).put("signIn", s.hasCredentials)
        val authority = s.url.substringAfter("://").substringBefore('/')
        // An address that carries a key, a sign-in or a query is as good as a password: left out.
        val secret = "{#" in PersonalUrls.conceal(s.url) || '@' in authority || '?' in s.url
        if (secret) out.put("concealedUrl", PersonalUrls.concealedRoot(s.url)) else out.put("url", s.url).put("idUrl", safeIdUrl(s))
        return out
    }

    private fun safeIdUrl(s: OpdsServer) = if ("{#" in PersonalUrls.conceal(s.idUrl)) "" else s.idUrl

    private fun settings(): JSONObject = JSONObject()
        .put("readerMode", prefs.readerMode.value.name)
        .put("theme", prefs.theme.value.name)
        .put("clearGlass", prefs.clearGlass.value)
        .put("keepScreenOn", prefs.keepScreenOn.value)
        .put("tapToTurn", prefs.tapToTurn.value)
        .put("reduceMotion", prefs.reduceMotion.value)
        .put("checkNewChapters", prefs.checkNewChapters.value)
        .put("notifyNewChapters", prefs.notifyNewChapters.value)
        .put("seriesReaderModes", JSONObject().also { out ->
            prefs.seriesReaderModes.value.filterKeys { !LocalScraper.isLocalKey(it) }
                .forEach { (key, mode) -> out.put(conceal(key, key), mode.name) }
        })
        .put("oldestFirst", JSONArray(prefs.oldestFirstSeries().filterNot(LocalScraper::isLocalKey).map { conceal(it, it) }))
        .put("notInterested", JSONArray(prefs.notInterested.value.filterNot(LocalScraper::isLocalKey).map { conceal(it, it) }))
        .put("pickedGenres", JSONArray(prefs.pickedGenres.value))
        .apply {
            reader?.let {
                put("pageFit", it.pageFit.value.name).put("volumeKeys", it.volumeKeys.value)
                    .put("continuousReading", it.continuous.value).put("brightness", it.brightness.value.toDouble())
            }
            downloads?.let { put("wifiOnly", it.wifiOnly.value).put("prefetchOnMobile", it.prefetchOnMobile.value) }
        }

    /** How many saved titles and history entries [text] holds. Throws [BackupException] when it is not a backup. */
    fun summary(text: String): Pair<Int, Int> {
        val file = parse(text)
        return file.optJSONArray("bookmarks").objects().size to file.optJSONArray("history").objects().size
    }

    private fun parse(text: String): JSONObject {
        val file = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw BackupException("This is not a Mangapill backup, or the file is damaged.", e)
        }
        if (file.optString("app") != APP) throw BackupException("This is not a Mangapill backup.")
        if (file.optInt("format") > FORMAT) throw BackupException("This backup was made by a newer version. Update Mangapill first.")
        return file
    }

    /**
     * Adds what the file holds to what is here. Nothing is removed, and where both know a title the
     * newer reading and the newer category are kept.
     */
    suspend fun restore(text: String): RestoreResult {
        val file = parse(text)
        // Servers first, so the titles of those that can be set up get their real ids.
        val (toAdd, renamed) = restoreServers(file.optJSONArray("servers").objects())
        // A server already set up here under another id: the file's titles belong to that one.
        fun here(raw: String): String = renamed.entries.fold(raw) { id, (old, new) ->
            val from = OpdsServer.SOURCE_PREFIX + old
            val to = OpdsServer.SOURCE_PREFIX + new
            when {
                id.startsWith("$from:") -> to + id.removePrefix(from)
                id.startsWith("m|$from|") -> "m|" + to + id.removePrefix("m|$from")
                else -> id
            }
        }
        var saved = 0
        var read = 0
        db.withTransaction {
            val known = (db.historyDao().getAllHistory().map { it.mangaId } + db.bookmarkDao().getAllBookmarks().map { it.mangaId })
                .filter(PersonalUrls::isPersonal).associateBy(PersonalUrls::conceal)
            fun localId(raw: String) = here(raw).let { known[it] ?: LibrarySync.reveal(it, it, prefs) }

            // A file never holds imported books, so rows naming one have nothing behind them.
            fun rows(name: String, id: String = "mangaId") =
                file.optJSONArray(name).objects().filterNot { LocalScraper.isLocalKey(it.optString(id)) }

            for (o in rows("titles", "id")) {
                val title = o.toManga() ?: continue
                val id = localId(title.id)
                if (db.mangaDao().getMangaById(id) != null) continue
                db.mangaDao().insertManga(if (id == title.id) title else title.copy(id = id, slug = id.substringAfter(':')))
            }
            for (o in rows("bookmarks")) {
                val row = o.toBookmark() ?: continue
                val id = localId(row.mangaId)
                val old = db.bookmarkDao().getBookmarkOnce(id)
                if (old == null || maxOf(row.addedAt, row.updatedAt) > maxOf(old.addedAt, old.updatedAt)) {
                    db.bookmarkDao().upsertBookmark(row.copy(mangaId = id))
                    saved++
                }
            }
            // Series that only have a place here: what it stands for is written down before the file's
            // rows join it, or the ticks before it would go.
            val detailed = (rows("chapterProgress") + rows("readMarks"))
                .map { localId(it.optString("mangaId")) }.toSet()
            detailed.forEach { db.historyDao().settlePlace(it) }
            for (o in rows("history")) {
                val row = o.toHistory() ?: continue
                val id = localId(row.mangaId)
                val place = row.copy(mangaId = id, chapterId = LibrarySync.reveal(here(row.chapterId), id, prefs))
                val old = db.historyDao().getHistoryOnce(id)
                if (old == null || row.lastReadAt > old.lastReadAt) {
                    db.historyDao().arriveAt(place)
                    read++
                }
                // The file says nothing but the place: everything before it was read.
                if (id !in detailed && db.historyDao().countChapterProgress(id) > 0) {
                    val below = db.historyDao().getReadMarkOnce(id)?.readBelow ?: 0f
                    if (row.chapterNumber > below) db.historyDao().upsertReadMark(ReadMarkEntity(id, row.chapterNumber))
                    if (db.historyDao().getChapterProgressOnce(id, place.chapterId) == null) db.historyDao().upsertChapterProgress(place.toChapterProgress())
                }
            }
            for (o in rows("chapterProgress")) {
                val rawId = o.optString("mangaId")
                val rawChapter = o.optString("chapterId")
                if (rawId.isEmpty() || rawChapter.isEmpty()) continue
                val id = localId(rawId)
                val chapter = LibrarySync.reveal(here(rawChapter), id, prefs)
                val old = db.historyDao().getChapterProgressOnce(id, chapter)
                val row = ChapterProgressEntity(
                    id, chapter, o.optDouble("chapterNumber", 0.0).toFloat(), o.optInt("lastReadPage", 1),
                    o.optDouble("scrollPercentage", 0.0).toFloat(), o.optBoolean("finished"), o.optLong("lastReadAt")
                )
                val keep = if (old == null || row.lastReadAt > old.lastReadAt) row else old
                db.historyDao().upsertChapterProgress(keep.copy(finished = row.finished || old?.finished == true))
            }
            val marks = db.historyDao().getAllReadMarks().associate { it.mangaId to it.readBelow }
            for (o in rows("readMarks")) {
                val rawId = o.optString("mangaId")
                if (rawId.isEmpty()) continue
                val id = localId(rawId)
                val below = o.optDouble("readBelow", 0.0).toFloat()
                if (below > (marks[id] ?: 0f)) db.historyDao().upsertReadMark(ReadMarkEntity(id, below))
            }
        }
        file.optJSONObject("settings")?.let { s -> restoreSettings(s) { raw -> here(raw).let { LibrarySync.reveal(it, it, prefs) } } }
        return RestoreResult(saved, read, toAdd)
    }

    /**
     * Sets up the servers that need nothing more. Returns how to name the others, and for those
     * already set up here under another id, the file's id to the one here.
     */
    private fun restoreServers(servers: List<JSONObject>): Pair<List<String>, Map<String, String>> {
        val toAdd = ArrayList<String>()
        val renamed = HashMap<String, String>()
        for (o in servers) {
            val id = o.optString("id")
            val name = o.optString("name")
            val url = o.optString("url")
            val concealed = o.optString("concealedUrl")
            if (id.isEmpty() || (url.isEmpty() && concealed.isEmpty())) continue
            val present = prefs.opdsServers.value.firstOrNull { it.id == id } ?: prefs.opdsServers.value.firstOrNull {
                (url.isNotEmpty() && it.url.trimEnd('/') == url.trimEnd('/')) ||
                    (concealed.isNotEmpty() && PersonalUrls.concealedRoot(it.url) == concealed)
            }
            if (present != null) {
                if (present.id != id) renamed[id] = present.id
                continue
            }
            val server = OpdsServer(id, name, url.ifEmpty { concealed }, idUrl = o.optString("idUrl"))
            if (url.isNotEmpty() && !o.optBoolean("signIn")) {
                prefs.saveOpdsServer(server)
            } else {
                // Adding it again by hand reconnects its history: it keeps the id it had.
                prefs.rememberRemoved(server)
                toAdd += if (url.isEmpty()) name else "$name ($url)"
            }
        }
        return toAdd to renamed
    }

    private fun restoreSettings(s: JSONObject, id: (String) -> String) {
        ReaderMode.entries.firstOrNull { it.name == s.optString("readerMode") }?.let(prefs::setReaderMode)
        AppTheme.entries.firstOrNull { it.name == s.optString("theme") }?.let(prefs::setTheme)
        fun flag(name: String, set: (Boolean) -> Unit) { if (s.has(name)) set(s.optBoolean(name)) }
        flag("clearGlass", prefs::setClearGlass)
        flag("keepScreenOn", prefs::setKeepScreenOn)
        flag("tapToTurn", prefs::setTapToTurn)
        flag("reduceMotion", prefs::setReduceMotion)
        flag("checkNewChapters", prefs::setCheckNewChapters)
        flag("notifyNewChapters", prefs::setNotifyNewChapters)
        s.optJSONObject("seriesReaderModes")?.let { modes ->
            val default = prefs.readerMode.value
            for (key in modes.keys()) {
                ReaderMode.entries.firstOrNull { it.name == modes.optString(key) }?.let { prefs.setSeriesReaderMode(id(key), it) }
            }
            // Setting a series' mode also changes the default: put that back.
            prefs.setReaderMode(default)
        }
        s.optJSONArray("oldestFirst").strings().forEach { prefs.setOldestFirst(id(it), true) }
        s.optJSONArray("notInterested").strings().forEach { prefs.addNotInterested(id(it)) }
        s.optJSONArray("pickedGenres").strings().takeIf { it.isNotEmpty() }?.let(prefs::setPickedGenres)
        reader?.let { r ->
            PageFit.entries.firstOrNull { it.name == s.optString("pageFit") }?.let(r::setPageFit)
            flag("volumeKeys", r::setVolumeKeys)
            flag("continuousReading", r::setContinuous)
            if (s.has("brightness")) r.setBrightness(s.optDouble("brightness", -1.0).toFloat())
        }
        downloads?.let { d ->
            flag("wifiOnly") { if (it != d.wifiOnly.value) d.setWifiOnly(it) }
            flag("prefetchOnMobile", d::setPrefetchOnMobile)
        }
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }

    companion object {
        private const val APP = "mangapill"
        private const val FORMAT = 1
        /** A library of thousands of titles is a few MB; anything far larger is not a backup. */
        const val MAX_BYTES = 30 * 1024 * 1024
    }
}

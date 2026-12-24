package com.mangapill.app.data.sync

import android.content.Context
import androidx.room.withTransaction
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.BookmarkEntity
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.opds.PersonalUrls
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.arriveAt
import com.mangapill.app.data.repository.normalizeTitle
import com.mangapill.app.data.repository.settlePlace
import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.ui.theme.AppTheme
import com.mangapill.app.data.scraper.BaseScraper
import com.mangapill.app.data.scraper.LocalScraper
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * What Mangapill syncs: reading progress per title, My List, the titles those two refer to (so a
 * title read on another device shows with its name and cover here) and the reader/appearance
 * settings. OPDS servers and their passwords stay on the device, and so do their addresses: titles
 * and chapters of a personal server are identified by address, which can hold a private key, so those
 * ids are concealed on the way out and turned back on the way in ([PersonalUrls]). The database keeps
 * the real ones.
 *
 * Imported files ([LocalScraper]) take no part: their rows are not sent, not taken from the cloud and
 * not removed by what another device did.
 */
object LibrarySync {
    private const val CATEGORIES = "categories"
    /** The status of every "bookmarks" row: the only one older versions ever wrote. */
    private const val SAVED = "READING"

    val collections: Map<String, CollectionSpec> = linkedMapOf(
        "history" to CollectionSpec.Records({ it.optString("mangaId") }, { it.optLong("lastReadAt") }),
        "bookmarks" to CollectionSpec.Records({ it.optString("mangaId") }),
        "titles" to CollectionSpec.Lookup,
        "preferences" to CollectionSpec.Blob,
        // Apart from "bookmarks", whose rows stay exactly as versions without categories write them:
        // those compare and rewrite them, and would undo a category or bring back a removed title.
        // They never read or write this collection. Last, so a server that refused it loses nothing else.
        CATEGORIES to CollectionSpec.Records({ it.optString("mangaId") }, { it.optLong("updatedAt") })
    )

    /** [onApplied]: called after a sync changed the library on this device. */
    fun create(
        context: Context, url: String, publicKey: String, db: AppDatabase, prefs: AppPrefs,
        client: OkHttpClient = BaseScraper.sharedClient, onApplied: () -> Unit = {}
    ): CloudSync {
        val store = SealedStore(context.getSharedPreferences("mangapill_cloud", Context.MODE_PRIVATE), setOf(CloudSync.SESSION))
        // The library as the sync last read it, to tell what changed here since.
        var seen: Map<String, Any?>? = null
        return CloudSync(
            url, publicKey, "mangapill", collections, store, client,
            read = { restoreIds(db, prefs); read(db, prefs).also { seen = it } },
            write = { write(db, prefs, it, seen); onApplied() },
            upgrade = ::upgrade,
            optional = setOf(CATEGORIES)
        )
    }

    internal suspend fun read(db: AppDatabase, prefs: AppPrefs): Map<String, Any?> {
        val history = db.historyDao().getAllHistory()
        val bookmarks = db.bookmarkDao().getAllBookmarks()
        val ids = (history.map { it.mangaId } + bookmarks.map { it.mangaId }).distinct()
        val titles = JSONObject()
        for (chunk in ids.chunked(500)) db.mangaDao().getMangasByIds(chunk).forEach { titles.put(it.id, it.toJson()) }
        val state = mapOf(
            "history" to JSONArray(history.map { it.toJson() }),
            "bookmarks" to JSONArray(bookmarks.map { JSONObject().put("mangaId", it.mangaId).put("status", SAVED).put("addedAt", it.addedAt) }),
            CATEGORIES to JSONArray(bookmarks.filter { it.updatedAt > 0 }.map {
                JSONObject().put("mangaId", it.mangaId).put("status", it.status).put("updatedAt", it.updatedAt)
            }),
            "titles" to titles,
            "preferences" to JSONObject()
                .put("readerMode", prefs.readerMode.value.name)
                .put("theme", prefs.theme.value.name)
                .put("clearGlass", prefs.clearGlass.value)
                .put("keepScreenOn", prefs.keepScreenOn.value)
                .put("tapToTurn", prefs.tapToTurn.value)
        )
        return state.mapValues { (kind, value) -> upgrade(kind, value) }
    }

    /**
     * A collection with the addresses of personal servers concealed. Applied to what is sent, to what
     * the cloud holds and to the last synced state, so rows an older version uploaded with an address
     * (and its key) match, and are replaced by the next sync.
     */
    internal fun upgrade(kind: String, data: Any?): Any? = conceal(kind, withoutImported(data))

    private fun withoutImported(data: Any?): Any? = when {
        data is JSONArray && data.objects().any { LocalScraper.isLocalKey(it.optString("mangaId")) } ->
            JSONArray(data.objects().filterNot { LocalScraper.isLocalKey(it.optString("mangaId")) })
        data is JSONObject && data.keys().asSequence().any(LocalScraper::isLocalKey) ->
            data.copy().also { out -> out.keys().asSequence().filter(LocalScraper::isLocalKey).toList().forEach { out.remove(it) } }
        else -> data
    }

    private fun conceal(kind: String, data: Any?): Any? = when (kind) {
        "history" -> (data as? JSONArray)?.let { rows -> JSONArray(rows.objects().map { o ->
            val id = o.optString("mangaId")
            val chapter = o.optString("chapterId")
            if (!PersonalUrls.isPersonal(id) && !PersonalUrls.isPersonal(chapter)) o
            else o.copy().put("mangaId", concealId(id, id)).put("chapterId", concealId(chapter, id))
        }) } ?: data
        "bookmarks", CATEGORIES -> (data as? JSONArray)?.let { rows -> JSONArray(rows.objects().map { o ->
            val id = o.optString("mangaId")
            if (PersonalUrls.isPersonal(id)) o.copy().put("mangaId", concealId(id, id)) else o
        }) } ?: data
        "titles" -> (data as? JSONObject)?.let { titles -> JSONObject().also { out ->
            for (key in titles.keys()) {
                val o = titles.optJSONObject(key) ?: continue
                if (!PersonalUrls.isPersonal(key)) { out.put(key, o); continue }
                val id = concealId(key, key)
                // The cover is an address on the server too, and no other device could load it.
                out.put(id, o.copy().put("id", id).put("slug", id.substringAfter(':')).put("coverImage", ""))
            }
        } } ?: data
        else -> data
    }

    /** [id] (of title [mangaId], or of one of its chapters) without the server's address. */
    internal fun concealId(id: String, mangaId: String): String =
        if (PersonalUrls.isPersonal(id) || PersonalUrls.isPersonal(mangaId)) PersonalUrls.conceal(id) else id

    /** The id on this device when its server is set up here; otherwise unchanged. */
    internal fun reveal(id: String, mangaId: String, prefs: AppPrefs): String {
        if (PersonalUrls.SERVER !in id) return id
        val source = if (id.startsWith("m|")) id.split('|')[1] else mangaId.substringBefore(':')
        val server = prefs.opdsServers.value.firstOrNull { it.sourceId == source } ?: return id
        return PersonalUrls.reveal(id, server.idUrl.ifEmpty { server.url }) ?: id
    }

    /**
     * Rows whose ids are still concealed although their server is set up here: another device synced
     * them before this one was updated, or the server was added again. Gives them their real ids.
     */
    internal suspend fun restoreIds(db: AppDatabase, prefs: AppPrefs) = db.withTransaction { restoreIdsNow(db, prefs) }

    private suspend fun restoreIdsNow(db: AppDatabase, prefs: AppPrefs) {
        val history = db.historyDao().getAllHistory()
        val bookmarks = db.bookmarkDao().getAllBookmarks()
        // Per-chapter progress is only concealed when it came from a backup file.
        val progress = db.historyDao().getAllChapterProgress().filter { PersonalUrls.SERVER in it.mangaId || PersonalUrls.SERVER in it.chapterId }
        val marks = db.historyDao().getAllReadMarks().filter { PersonalUrls.SERVER in it.mangaId }
        if (history.none { PersonalUrls.SERVER in it.mangaId || PersonalUrls.SERVER in it.chapterId } &&
            bookmarks.none { PersonalUrls.SERVER in it.mangaId } && progress.isEmpty() && marks.isEmpty()
        ) return
        // Before the history rows: replacing one of those forgets the progress under its old id.
        for (p in progress) {
            val row = p.copy(mangaId = reveal(p.mangaId, p.mangaId, prefs), chapterId = reveal(p.chapterId, p.mangaId, prefs))
            if (row == p) continue
            val there = db.historyDao().getChapterProgressOnce(row.mangaId, row.chapterId)
            val newer = if (there == null || there.lastReadAt < row.lastReadAt) row else there
            db.historyDao().upsertChapterProgress(newer.copy(finished = row.finished || there?.finished == true))
            db.historyDao().deleteOneChapter(p.mangaId, p.chapterId)
        }
        for (m in marks) {
            val id = reveal(m.mangaId, m.mangaId, prefs)
            if (id == m.mangaId) continue
            val there = db.historyDao().getReadMarkOnce(id)?.readBelow ?: 0f
            db.historyDao().upsertReadMark(m.copy(mangaId = id, readBelow = maxOf(m.readBelow, there)))
            db.historyDao().deleteReadMark(m.mangaId)
        }
        suspend fun title(old: String, new: String) {
            if (old == new || db.mangaDao().getMangaById(new) != null) return
            db.mangaDao().getMangaById(old)?.let { db.mangaDao().insertManga(it.copy(id = new, slug = new.substringAfter(':'))) }
        }
        val stamps = history.associate { it.mangaId to it.lastReadAt }
        for (h in history) {
            val row = h.copy(mangaId = reveal(h.mangaId, h.mangaId, prefs), chapterId = reveal(h.chapterId, h.mangaId, prefs))
            if (row == h) continue
            title(h.mangaId, row.mangaId)
            if (row.mangaId != h.mangaId) {
                db.historyDao().deletePlace(h.mangaId)
                if ((stamps[row.mangaId] ?: Long.MIN_VALUE) >= row.lastReadAt) continue
            }
            db.historyDao().upsertHistory(row)
        }
        for (b in bookmarks) {
            val id = reveal(b.mangaId, b.mangaId, prefs)
            if (id == b.mangaId) continue
            title(b.mangaId, id)
            db.bookmarkDao().deleteBookmark(b.mangaId)
            // Saved again here in the meantime: the newer choice of category stays.
            val there = bookmarks.firstOrNull { it.mangaId == id }
            if (there == null || there.updatedAt < b.updatedAt) db.bookmarkDao().upsertBookmark(b.copy(mangaId = id))
        }
    }

    private fun JSONObject.copy(): JSONObject = JSONObject().also { out -> for (k in keys()) out.put(k, opt(k)) }

    /**
     * Makes the library here what [state] says. [seen] is the library [state] was worked out from: a
     * page turned or a title saved since then is merged in, never overwritten or taken for removed.
     */
    internal suspend fun write(db: AppDatabase, prefs: AppPrefs, state: Map<String, Any?>, seen: Map<String, Any?>? = null) {
        val syncedTitles = state["titles"] as? JSONObject
        db.withTransaction {
            val now = if (seen == null) null else read(db, prefs)
            fun current(kind: String): List<JSONObject> {
                val value = state[kind]
                val changed = now != null && CloudMerge.canonical(now[kind]) != CloudMerge.canonical(seen?.get(kind))
                return ((if (changed) CloudMerge.merge(collections.getValue(kind), seen?.get(kind), now?.get(kind), value) else value) as? JSONArray).objects()
            }
            val incoming = current("history").mapNotNull { it.toHistory() }.filterNot { LocalScraper.isLocalKey(it.mangaId) }
            val saved = current("bookmarks").mapNotNull { it.toBookmark() }.filterNot { LocalScraper.isLocalKey(it.mangaId) }
            // Titles first: history and My List are shown through them. Ones already here are kept
            // as they are (they may be fresher than the synced copy).
            val here = db.historyDao().getAllHistory()
            // Ids as they are on this device: from the rows already here, else from the server's address.
            val known = (here.map { it.mangaId } + db.bookmarkDao().getAllBookmarks().map { it.mangaId })
                .filter(PersonalUrls::isPersonal).associateBy(PersonalUrls::conceal)
            fun localId(id: String) = known[id] ?: reveal(id, id, prefs)
            val chapters = here.associate { it.mangaId to it.chapterId }
            val history = incoming.map { h ->
                val id = localId(h.mangaId)
                val chapter = chapters[id]?.takeIf { concealId(it, id) == h.chapterId } ?: reveal(h.chapterId, id, prefs)
                h.copy(mangaId = id, chapterId = chapter)
            }
            val categories = current(CATEGORIES).associateBy { localId(it.optString("mangaId")) }
            val bookmarks = saved.map { row ->
                val id = localId(row.mangaId)
                // One from before the title was saved (removed and saved again since) no longer applies.
                val category = categories[id]?.takeIf { it.optLong("updatedAt") >= row.addedAt }
                BookmarkEntity(id, category?.optString("status") ?: SAVED, row.addedAt, category?.optLong("updatedAt") ?: 0L)
            }
            val titles = JSONObject()
            syncedTitles?.keys()?.forEach { k -> syncedTitles.optJSONObject(k)?.let { titles.put(localId(k), it) } }
            val wanted = (history.map { it.mangaId } + bookmarks.map { it.mangaId }).distinct()
            val have = wanted.chunked(500).flatMap { db.mangaDao().getMangasByIds(it) }.map { it.id }.toSet()
            val missing = wanted.filter { it !in have }.mapNotNull { id ->
                titles.optJSONObject(id)?.toManga()?.let { if (PersonalUrls.isPersonal(id)) it.copy(id = id, slug = id.substringAfter(':')) else it }
            }
            if (missing.isNotEmpty()) db.mangaDao().insertMangas(missing)

            val keepHistory = history.map { it.mangaId }.toSet()
            // A series moved to another source on the other device keeps the ticks it had under its old
            // id, as it does there (ticks are not synced). A real removal takes them along.
            val names = keepHistory.toList().chunked(500).flatMap { db.mangaDao().getMangasByIds(it) }.map { normalizeTitle(it.title) }.filter { it.isNotEmpty() }.toSet()
            db.historyDao().getAllHistory().filter { it.mangaId !in keepHistory && !LocalScraper.isLocalKey(it.mangaId) }.forEach {
                val title = db.mangaDao().getMangasByIds(listOf(it.mangaId)).firstOrNull()?.title
                if (title != null && normalizeTitle(title) in names) {
                    db.historyDao().settlePlace(it.mangaId)
                    db.historyDao().deletePlace(it.mangaId)
                } else {
                    db.historyDao().deleteHistory(it.mangaId)
                }
            }
            val places = here.associateBy { it.mangaId }
            history.filter { it != places[it.mangaId] }.forEach { db.historyDao().arriveAt(it) }

            val keepBookmarks = bookmarks.map { it.mangaId }.toSet()
            db.bookmarkDao().getAllBookmarks().filter { it.mangaId !in keepBookmarks && !LocalScraper.isLocalKey(it.mangaId) }.forEach { db.bookmarkDao().deleteBookmark(it.mangaId) }
            db.bookmarkDao().upsertBookmarks(bookmarks)
        }
        (state["preferences"] as? JSONObject)?.let { p ->
            ReaderMode.entries.firstOrNull { it.name == p.optString("readerMode") }?.let { if (it != prefs.readerMode.value) prefs.setReaderMode(it) }
            AppTheme.entries.firstOrNull { it.name == p.optString("theme") }?.let { if (it != prefs.theme.value) prefs.setTheme(it) }
            if (p.has("clearGlass") && p.optBoolean("clearGlass") != prefs.clearGlass.value) prefs.setClearGlass(p.optBoolean("clearGlass"))
            if (p.has("keepScreenOn") && p.optBoolean("keepScreenOn") != prefs.keepScreenOn.value) prefs.setKeepScreenOn(p.optBoolean("keepScreenOn"))
            if (p.has("tapToTurn") && p.optBoolean("tapToTurn") != prefs.tapToTurn.value) prefs.setTapToTurn(p.optBoolean("tapToTurn"))
        }
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    internal fun ReadingHistoryEntity.toJson() = JSONObject()
        .put("mangaId", mangaId).put("chapterId", chapterId).put("chapterNumber", chapterNumber.toDouble())
        .put("lastReadPage", lastReadPage).put("scrollPercentage", scrollPercentage.toDouble()).put("lastReadAt", lastReadAt)

    internal fun JSONObject.toHistory(): ReadingHistoryEntity? {
        val id = optString("mangaId")
        val chapter = optString("chapterId")
        if (id.isEmpty() || chapter.isEmpty()) return null
        return ReadingHistoryEntity(
            mangaId = id, chapterId = chapter, chapterNumber = optDouble("chapterNumber", 0.0).toFloat(),
            lastReadPage = optInt("lastReadPage", 1), scrollPercentage = optDouble("scrollPercentage", 0.0).toFloat(),
            lastReadAt = optLong("lastReadAt")
        )
    }

    // updatedAt only once there is one, so unchanged rows stay exactly as older versions write them.
    internal fun BookmarkEntity.toJson() = JSONObject().put("mangaId", mangaId).put("status", status).put("addedAt", addedAt)
        .also { if (updatedAt > 0) it.put("updatedAt", updatedAt) }

    internal fun JSONObject.toBookmark(): BookmarkEntity? {
        val id = optString("mangaId")
        if (id.isEmpty()) return null
        return BookmarkEntity(id, optString("status", "READING"), optLong("addedAt"), optLong("updatedAt"))
    }

    internal fun MangaEntity.toJson() = JSONObject()
        .put("id", id).put("title", title).put("slug", slug).put("coverImage", coverImage)
        .put("synopsis", synopsis.take(600)).put("status", status).put("rating", rating.toDouble())
        .put("genresCsv", genresCsv).put("sourceId", sourceId).put("latestChapterNumber", latestChapterNumber.toDouble())

    internal fun JSONObject.toManga(): MangaEntity? {
        val id = optString("id")
        val title = optString("title")
        if (id.isEmpty() || title.isEmpty()) return null
        return MangaEntity(
            id = id, title = title, slug = optString("slug"), coverImage = optString("coverImage"),
            synopsis = optString("synopsis"), status = optString("status", "UNKNOWN"),
            rating = optDouble("rating", 0.0).toFloat(), genresCsv = optString("genresCsv"),
            sourceId = optString("sourceId"), latestChapterNumber = optDouble("latestChapterNumber", 0.0).toFloat()
        )
    }
}

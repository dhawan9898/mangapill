package com.mangapill.app.data.download

import android.net.Uri
import com.mangapill.app.data.ErrorText
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.scraper.BaseScraper
import com.mangapill.app.data.scraper.OwnServerCalls
import com.mangapill.app.data.scraper.ScraperException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException

sealed interface DownloadState {
    /** Waiting for its turn (or for a connection it is allowed to use). */
    object Queued : DownloadState
    /** [total] is 0 while the page list is still being looked up. */
    data class Running(val done: Int, val total: Int) : DownloadState
    object Done : DownloadState
    data class Failed(val message: String) : DownloadState
}

/** One chapter to save, as passed to [ChapterDownloads.downloadAll]. */
data class DownloadRequest(val chapter: Chapter, val loadPages: (suspend () -> List<PageImage>)? = null)

/**
 * Chapters saved for reading offline. Unlike the image cache (which is trimmed and can be cleared),
 * a downloaded chapter stays until it is removed: its pages are files under [root], one folder per
 * chapter, and a chapter counts as downloaded once its [INDEX] file is written (after the last page)
 * and every page it counts is there.
 * The title's chapter list is saved next to them, so the title still opens without a connection.
 *
 * Chapters not finished yet are a queue saved in [root]/[QUEUE], one file each, so they carry on
 * after the app is closed: pages already saved are not fetched again. [runQueue] works through it;
 * the app runs that from a background worker (see DownloadWork.kt), asked for through [onQueued].
 */
class ChapterDownloads(
    private val root: File,
    private val client: OkHttpClient = BaseScraper.sharedClient,
    /**
     * Asks for [runQueue] to be run; true when the reader just asked for something, false when a
     * saved queue was found at start-up. Without it the queue runs here, at once.
     */
    private val onQueued: ((Boolean) -> Unit)? = null,
    /** Whether there is a connection at all: a failure without one leaves the chapter queued. */
    private val online: () -> Boolean = { true },
    /** Whether downloading is allowed on the current connection ("Wi-Fi only"). */
    private val allowed: () -> Boolean = { true }
) {
    private val calls = OwnServerCalls(client)

    /** Looks up the pages of a chapter restored from the saved queue. */
    @Volatile
    var loader: (suspend (sourceId: String, mangaId: String, chapter: Chapter) -> List<PageImage>)? = null

    private class Entry(
        val key: String,
        val sourceId: String,
        val mangaId: String,
        val chapter: Chapter,
        val addedAt: Long,
        val loadPages: (suspend () -> List<PageImage>)?
    ) {
        @Volatile var error: String? = null
        /** The page list the saved pages belong to: a different one starts over. */
        @Volatile var signature: String? = null
    }

    private val scope = com.mangapill.app.data.appScope("downloads")
    /** All writes of the queue and chapter lists, one at a time and in the order asked for. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val disk = com.mangapill.app.data.appScope("downloads-disk", Dispatchers.IO.limitedParallelism(1))
    // Two chapters at a time: "download all" must not open hundreds of connections to one site.
    private val slots = Semaphore(2)

    // Guarded by [lock].
    private val lock = Any()
    private val queue = LinkedHashMap<String, Entry>()
    private val active = HashMap<String, Job>()
    private val removed = HashSet<String>()
    private val deleting = HashSet<String>()

    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())

    /** State of every chapter that is downloaded, queued, downloading or failed, by [keyOf]. */
    val states: StateFlow<Map<String, DownloadState>> = _states

    private val _usedBytes = MutableStateFlow(0L)

    /** Space used by saved pages, kept up to date as they are written and removed. */
    val usedBytes: StateFlow<Long> = _usedBytes

    private val restored = CompletableDeferred<Unit>()

    init {
        disk.launch {
            try {
                restore()
            } finally {
                restored.complete(Unit)
            }
            if (hasWork()) wake(asked = false)
        }
    }

    fun keyOf(sourceId: String, mangaId: String, chapterId: String): String =
        "${hash("$sourceId:$mangaId")}/${hash(chapterId)}"

    internal fun titleDir(sourceId: String, mangaId: String) = File(root, hash("$sourceId:$mangaId"))

    private fun queueFile(key: String) = File(File(root, QUEUE), key.replace('/', '_') + ".json")

    private fun setState(key: String, state: DownloadState?) =
        _states.update { if (state == null) it - key else it + (key to state) }

    /** True while some chapter is waiting or downloading (failed ones do not count). */
    fun hasWork(): Boolean = synchronized(lock) { queue.values.any { it.error == null } }

    /** Chapters waiting or downloading. */
    fun pendingCount(): Int = synchronized(lock) { queue.values.count { it.error == null } }

    private fun wake(asked: Boolean = true) {
        val host = onQueued
        if (host != null) host(asked) else scope.launch { runQueue() }
    }

    /** True while a chapter is being fetched right now. */
    fun isRunning(): Boolean = synchronized(lock) { active.isNotEmpty() }

    /** Reads what is on disk: finished chapters, the saved queue, and leftovers to clear. */
    private fun restore() {
        var bytes = 0L
        val saved = HashMap<String, DownloadState>()
        val waiting = File(root, QUEUE).listFiles().orEmpty().mapNotNull { file ->
            val entry = runCatching { decodeEntry(file.readText()) }.getOrNull()
            if (entry == null) file.delete()
            entry
        }.sortedBy { it.addedAt }
        val waitingKeys = waiting.mapTo(HashSet()) { it.key }
        root.listFiles()?.filter { it.isDirectory && it.name != QUEUE }?.forEach { title ->
            title.listFiles()?.filter { it.isDirectory }?.forEach { chapter ->
                val key = "${title.name}/${chapter.name}"
                when {
                    completePages(chapter) != null -> {
                        saved[key] = DownloadState.Done
                        bytes += dirBytes(chapter)
                    }
                    key in waitingKeys -> bytes += dirBytes(chapter)
                    // Left by a download that was cut off before the queue was saved: nothing
                    // would ever finish or show it.
                    else -> chapter.deleteRecursively()
                }
            }
            pruneTitle(title.name, waitingKeys)
        }
        _usedBytes.value = bytes
        synchronized(lock) {
            for (entry in waiting) {
                if (entry.key in saved) {
                    queueFile(entry.key).delete()
                } else if (entry.key !in queue && entry.key !in deleting) {
                    queue[entry.key] = entry
                    saved[entry.key] = entry.error?.let { DownloadState.Failed(it) } ?: DownloadState.Queued
                }
            }
        }
        _states.update { saved + it }
    }

    /** Removes a title's folder once no chapter of it is saved or waiting. */
    private fun pruneTitle(name: String, waitingKeys: Set<String>) {
        val dir = File(root, name)
        if (dir.listFiles()?.any { it.isDirectory } == true) return
        if (waitingKeys.any { it.startsWith("$name/") }) return
        dir.deleteRecursively()
    }

    private fun dirBytes(dir: File): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    private fun deleteChapterDir(key: String) {
        val dir = File(root, key)
        val bytes = dirBytes(dir)
        if (dir.deleteRecursively()) _usedBytes.update { (it - bytes).coerceAtLeast(0) }
    }

    /** The saved pages of a chapter, or null when it is not (completely) downloaded. */
    fun localPages(sourceId: String, mangaId: String, chapterId: String): List<PageImage>? {
        val key = keyOf(sourceId, mangaId, chapterId)
        val dir = File(root, key)
        val index = File(dir, INDEX)
        if (!index.isFile) return null
        val files = completePages(dir)
        // A page was lost, or an earlier version saved a site's "blocked" web page as a picture: read
        // the chapter online instead, and offer to download it again.
        if (files == null || files.any { looksLikeText(it) }) {
            index.delete()
            if (synchronized(lock) { key !in queue }) setState(key, null)
            return null
        }
        return files.mapIndexed { i, file -> PageImage(pageNumber = i + 1, imageUrl = Uri.fromFile(file).toString(), referer = null) }
    }

    /** The page files of a chapter marked complete, or null when the marker or any page is missing. */
    private fun completePages(dir: File): List<File>? {
        val count = runCatching { File(dir, INDEX).readText().trim().toInt() }.getOrNull() ?: return null
        val files = ArrayList<File>()
        for (number in 1..count) {
            val file = File(dir, pageName(number))
            if (!file.isFile || file.length() == 0L) return null
            files += file
        }
        return files.ifEmpty { null }
    }

    /**
     * Saves [chapter] in the background. [chapters] is the title's chapter list (kept for offline use)
     * and [loadPages] looks up the chapter's pages. Does nothing when it is saved or on its way.
     */
    fun download(
        sourceId: String,
        mangaId: String,
        chapter: Chapter,
        chapters: List<Chapter>,
        loadPages: suspend () -> List<PageImage>
    ) = downloadAll(sourceId, mangaId, listOf(DownloadRequest(chapter, loadPages)), chapters)

    /** [download] for many chapters at once: they are fetched oldest first, the order they are read in. */
    fun downloadAll(sourceId: String, mangaId: String, requests: List<DownloadRequest>, chapters: List<Chapter>) {
        val now = System.currentTimeMillis()
        val added = synchronized(lock) {
            requests.sortedBy { it.chapter.chapterNumber }.mapIndexedNotNull { i, request ->
                val key = keyOf(sourceId, mangaId, request.chapter.id)
                val queued = queue[key]
                when {
                    _states.value[key] is DownloadState.Done && completePages(File(root, key)) != null -> null
                    queued != null && queued.error == null -> null
                    else -> Entry(key, sourceId, mangaId, request.chapter, now + i, request.loadPages).also {
                        // A retry keeps the pages the failed try saved.
                        it.signature = queued?.signature
                        queue.remove(key)
                        queue[key] = it
                    }
                }
            }
        }
        if (added.isEmpty()) return
        _states.update { it + added.associate { e -> e.key to DownloadState.Queued } }
        disk.launch {
            runCatching { saveTitle(sourceId, mangaId, chapters) }
            added.forEach { persist(it.key) }
            wake()
        }
    }

    /** Saves the queue entry of [key] as it is now, or removes its file when it has left the queue. */
    private fun persist(key: String) {
        val entry = synchronized(lock) { queue[key] }
        val file = queueFile(key)
        if (entry == null) {
            file.delete()
            return
        }
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(encodeEntry(entry))
            part.renameTo(file)
        }
    }

    /** Removes a saved chapter, or takes it out of the queue (stopping it when it is downloading). */
    fun remove(sourceId: String, mangaId: String, chapterId: String) = removeByKey(keyOf(sourceId, mangaId, chapterId))

    fun removeByKey(key: String) = removeKeys(listOf(key))

    fun removeKeys(keys: Collection<String>) {
        val idle = synchronized(lock) {
            keys.filter { key ->
                queue.remove(key)
                val running = active[key]
                if (running != null) {
                    // The runner deletes the files once the download has really stopped.
                    removed.add(key)
                    running.cancel()
                    false
                } else {
                    deleting.add(key)
                }
            }
        }
        _states.update { it - keys.toSet() }
        disk.launch {
            for (key in keys) persist(key)
            for (key in idle) {
                deleteChapterDir(key)
                val queuedAgain = synchronized(lock) {
                    deleting.remove(key)
                    key in queue
                }
                if (!queuedAgain) {
                    setState(key, null)
                    pruneTitle(key.substringBefore('/'), synchronized(lock) { queue.keys.toSet() })
                }
            }
            if (hasWork()) wake()
        }
    }

    /** Takes every chapter that is not finished out of the queue, failed ones included. */
    fun cancelAll() = removeKeys(synchronized(lock) { queue.keys.toList() })

    /** Tries the failed chapters again. */
    fun retryFailed() {
        val keys = synchronized(lock) {
            queue.values.filter { it.error != null }.onEach { it.error = null }.map { it.key }
        }
        if (keys.isEmpty()) return
        _states.update { it + keys.associateWith { DownloadState.Queued } }
        disk.launch {
            keys.forEach { persist(it) }
            wake()
        }
    }

    /** Bytes used by everything saved here. */
    fun sizeBytes(): Long = _usedBytes.value

    /** Stops every running download and removes every saved chapter. */
    fun removeAll() {
        synchronized(lock) {
            queue.clear()
            removed.addAll(active.keys)
            active.values.forEach { it.cancel() }
        }
        _states.value = emptyMap()
        disk.launch {
            root.deleteRecursively()
            _usedBytes.value = 0
        }
    }

    /**
     * Downloads queued chapters until none is left (or none may be downloaded right now). Cancelling
     * it stops the downloads and leaves them queued, keeping the pages already saved.
     */
    suspend fun runQueue() {
        restored.await()
        coroutineScope {
            repeat(2) { launch { while (slots.withPermit { runNext() }) Unit } }
        }
    }

    /** Runs the next waiting chapter; false when there was nothing to do. */
    private suspend fun runNext(): Boolean {
        if (!allowed()) return false
        var ran: Entry? = null
        coroutineScope {
            val (entry, job) = synchronized(lock) {
                val next = queue.values.firstOrNull { it.error == null && it.key !in active && it.key !in deleting }
                    ?: return@coroutineScope
                val job = launch(start = CoroutineStart.LAZY) { fetchChapter(next) }
                active[next.key] = job
                next to job
            }
            ran = entry
            try {
                job.start()
                job.join()
            } finally {
                release(entry)
            }
        }
        // Offline, the chapter stays queued: stop here rather than try it again at once.
        return ran != null && (online() || synchronized(lock) { queue[ran!!.key] !== ran })
    }

    private fun release(entry: Entry) {
        val key = entry.key
        val wasRemoved = synchronized(lock) {
            removed.remove(key).also { if (it) deleteChapterDir(key) }.also { active.remove(key) }
        }
        val current = synchronized(lock) { queue[key] }
        when {
            wasRemoved && current == null -> setState(key, null)
            current != null && current.error == null -> setState(key, DownloadState.Queued)
        }
    }

    private suspend fun fetchChapter(entry: Entry) {
        val key = entry.key
        val dir = File(root, key)
        try {
            setState(key, DownloadState.Running(0, 0))
            val load = entry.loadPages
                ?: loader?.let { l -> suspend { l(entry.sourceId, entry.mangaId, entry.chapter) } }
                ?: throw IOException("Open the series and download this chapter again")
            val pages = load()
            if (pages.isEmpty()) throw IOException("This chapter has no pages")
            val signature = signatureOf(pages)
            if (entry.signature != null && entry.signature != signature) deleteChapterDir(key)
            entry.signature = signature
            disk.launch { persist(key) }
            dir.mkdirs()
            // A marker left from before must not call the chapter complete while it is fetched again.
            val index = File(dir, INDEX)
            val stale = index.length()
            if (index.delete()) _usedBytes.update { (it - stale).coerceAtLeast(0) }
            var shownAt = 0L
            pages.forEachIndexed { i, page ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val target = File(dir, pageName(i + 1))
                if (!(target.isFile && isImage(target))) fetch(page, target)
                // Every copy of the state map reaches every screen: a few times a second is enough.
                val now = System.nanoTime()
                if (i == 0 || now - shownAt > PROGRESS_INTERVAL_NS) {
                    shownAt = now
                    setState(key, DownloadState.Running(i + 1, pages.size))
                }
            }
            // Written whole or not at all: half a marker would not say how many pages there are.
            val part = File(dir, "$INDEX.part")
            part.writeText(pages.size.toString())
            if (!part.renameTo(index)) throw IOException("Could not save the chapter")
            _usedBytes.update { it + index.length() }
            val finished = synchronized(lock) {
                (queue[key] === entry).also { if (it) queue.remove(key) }
            }
            if (finished) {
                setState(key, DownloadState.Done)
                disk.launch { persist(key) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!online()) return
            val message = failureMessage(e)
            val failed = synchronized(lock) {
                (queue[key] === entry).also { if (it) entry.error = message }
            }
            if (!failed) return
            setState(key, DownloadState.Failed(message))
            disk.launch { persist(key) }
            com.mangapill.app.data.ErrorReporter.report(
                "download", "Chapter download failed: ${e.message ?: e.javaClass.simpleName}", e,
                mapOf("source" to entry.sourceId, "manga" to entry.mangaId, "chapter" to entry.chapter.chapterNumber)
            )
        }
    }

    /**
     * Network and source errors in the same plain words as the rest of the app; the download's own
     * messages (which page failed, no space left) are already written for the reader.
     */
    private fun failureMessage(e: Exception): String = when (e) {
        is ScraperException, is UnknownHostException, is ConnectException, is SocketTimeoutException, is SSLException ->
            ErrorText.describe(e)
        else -> e.message ?: "Download failed"
    }

    private suspend fun fetch(page: PageImage, target: File) {
        val url = page.imageUrl.toHttpUrl()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BaseScraper.imageUserAgent(url.host))
            .apply { page.referer?.let { header("Referer", it) } }
            .build()
        val part = File(target.parentFile, target.name + ".part")
        var last: IOException? = null
        for (attempt in 1..ATTEMPTS) {
            if ((target.parentFile?.usableSpace ?: Long.MAX_VALUE) in 1 until MIN_FREE_BYTES) {
                throw IOException("Not enough free space on the phone")
            }
            var wait = attempt * 500L
            try {
                val call = calls.newCall(request)
                coroutineScope {
                    // Stopping the download must also stop a request that is waiting on the network.
                    val watcher = launch {
                        try {
                            awaitCancellation()
                        } finally {
                            call.cancel()
                        }
                    }
                    try {
                        call.execute().use { response ->
                            if (!response.isSuccessful) {
                                if (response.code == 429) {
                                    response.header("Retry-After")?.toLongOrNull()?.let { wait = (it * 1000).coerceIn(wait, 30_000L) }
                                }
                                throw IOException("Page ${page.pageNumber}: HTTP ${response.code}")
                            }
                            val body = response.body ?: throw IOException("Page ${page.pageNumber} is empty")
                            part.outputStream().use { out -> body.byteStream().copyTo(out) }
                            if (part.length() == 0L) throw IOException("Page ${page.pageNumber} is empty")
                            if (!isImage(part)) throw IOException("Page ${page.pageNumber}: the site sent something other than a picture")
                            val old = target.length()
                            if (!part.renameTo(target)) throw IOException("Could not save page ${page.pageNumber}")
                            _usedBytes.update { it - old + target.length() }
                        }
                    } finally {
                        watcher.cancel()
                    }
                }
                return
            } catch (e: IOException) {
                part.delete()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                last = e
                if (attempt < ATTEMPTS) delay(wait)
            }
        }
        throw last ?: IOException("Download failed")
    }

    /** Keeps the title's chapter list and identity next to its chapters. */
    private fun saveTitle(sourceId: String, mangaId: String, chapters: List<Chapter>) {
        val dir = titleDir(sourceId, mangaId)
        dir.mkdirs()
        File(dir, TITLE).writeText(JSONObject().put("sourceId", sourceId).put("mangaId", mangaId).toString())
        if (chapters.isNotEmpty()) File(dir, CHAPTERS).writeText(encodeChapters(chapters))
    }

    /** The chapter list saved with this title's downloads, or null when it has none. */
    fun savedChapterList(sourceId: String, mangaId: String): List<Chapter>? =
        chaptersIn(titleDir(sourceId, mangaId)).takeIf { it.isNotEmpty() }

    private fun chaptersIn(dir: File): List<Chapter> {
        val file = File(dir, CHAPTERS)
        if (!file.isFile) return emptyList()
        return runCatching { decodeChapters(file.readText()) }.getOrDefault(emptyList())
    }

    /**
     * Every title with chapters saved or queued, for the Downloads list. [candidates] are
     * "sourceId:mangaId" keys that may own a folder saved by an earlier version, which recorded
     * only a hash of it; [sourceIds] are tried against the saved chapter list for the same reason.
     * Reads the disk: call it off the main thread.
     */
    fun titles(candidates: Collection<String>, sourceIds: Collection<String>): List<DownloadedTitle> {
        val byHash = candidates.associateBy { hash(it) }
        val waiting = synchronized(lock) { queue.values.toList() }
        val states = _states.value
        return states.keys.groupBy { it.substringBefore('/') }.map { (folder, keys) ->
            val dir = File(root, folder)
            val list = chaptersIn(dir)
            val byChapterHash = list.associateBy { hash(it.id) }
            val queued = waiting.filter { it.key.startsWith("$folder/") }.associateBy { it.key }
            var identity: Pair<String, String>? = queued.values.firstOrNull()?.let { it.sourceId to it.mangaId }
                ?: runCatching {
                    val o = JSONObject(File(dir, TITLE).readText())
                    o.getString("sourceId") to o.getString("mangaId")
                }.getOrNull()
            if (identity == null) {
                val key = byHash[folder]
                    ?: list.firstOrNull()?.let { c -> sourceIds.map { "$it:${c.mangaId}" }.firstOrNull { hash(it) == folder } }
                identity = key?.let { it.substringBefore(':') to it.substringAfter(':') }
            }
            val chapters = keys.map { key ->
                DownloadedChapter(
                    key = key,
                    chapter = queued[key]?.chapter ?: byChapterHash[key.substringAfter('/')],
                    state = states.getValue(key),
                    bytes = dirBytes(File(root, key))
                )
            }.sortedBy { it.chapter?.chapterNumber ?: Float.MAX_VALUE }
            DownloadedTitle(folder, identity?.first, identity?.second, chapters)
        }
    }

    private fun encodeEntry(e: Entry): String = JSONObject()
        .put("sourceId", e.sourceId)
        .put("mangaId", e.mangaId)
        .put("addedAt", e.addedAt)
        .put("chapter", JSONArray(encodeChapters(listOf(e.chapter))).getJSONObject(0))
        .putOpt("error", e.error)
        .putOpt("signature", e.signature)
        .toString()

    private fun decodeEntry(json: String): Entry {
        val o = JSONObject(json)
        val chapter = decodeChapters(JSONArray().put(o.getJSONObject("chapter")).toString()).single()
        val sourceId = o.getString("sourceId")
        val mangaId = o.getString("mangaId")
        return Entry(keyOf(sourceId, mangaId, chapter.id), sourceId, mangaId, chapter, o.optLong("addedAt"), null).also {
            it.error = if (o.has("error")) o.getString("error") else null
            it.signature = if (o.has("signature")) o.getString("signature") else null
        }
    }

    companion object {
        private const val INDEX = "pages"
        private const val CHAPTERS = "chapters.json"
        private const val TITLE = "title.json"
        private const val QUEUE = ".queue"
        private const val ATTEMPTS = 3
        private const val MIN_FREE_BYTES = 50L * 1024 * 1024
        private const val PROGRESS_INTERVAL_NS = 250_000_000L

        private fun pageName(number: Int) = "%04d".format(java.util.Locale.ROOT, number)

        private fun hash(text: String): String =
            MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

        /** File names, not whole addresses: sites hand out new hosts and tokens for the same pages. */
        private fun signatureOf(pages: List<PageImage>): String =
            hash(pages.joinToString("\n") { it.imageUrl.substringBefore('?').substringAfterLast('/') })

        private fun head(file: File, size: Int): ByteArray = file.inputStream().use { input ->
            val buffer = ByteArray(size)
            var read = 0
            while (read < size) {
                val n = input.read(buffer, read, size - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }

        /** JPEG, PNG, GIF, WebP, BMP, AVIF or HEIF, by the file's first bytes. */
        internal fun isImage(file: File): Boolean {
            val b = head(file, 12)
            fun at(offset: Int, text: String) =
                b.size >= offset + text.length && text.indices.all { b[offset + it] == text[it].code.toByte() }
            return (b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()) ||
                (at(1, "PNG") && b[0] == 0x89.toByte()) ||
                at(0, "GIF8") || at(0, "BM") ||
                (at(0, "RIFF") && at(8, "WEBP")) ||
                at(4, "ftyp")
        }

        /** A web page or an error message: what earlier versions could save in place of a picture. */
        private fun looksLikeText(file: File): Boolean {
            val start = String(head(file, 64), Charsets.ISO_8859_1).trimStart('\uFEFF', 'ï', '»', '¿', ' ', '\t', '\r', '\n')
            return start.startsWith("<") || start.startsWith("{")
        }

        internal fun encodeChapters(chapters: List<Chapter>): String {
            val out = JSONArray()
            for (c in chapters) {
                val o = JSONObject()
                o.put("id", c.id)
                o.put("mangaId", c.mangaId)
                o.put("number", c.chapterNumber.toDouble())
                if (c.title != null) o.put("title", c.title)
                if (c.releaseDate != null) o.put("date", c.releaseDate)
                o.put("url", c.url)
                out.put(o)
            }
            return out.toString()
        }

        internal fun decodeChapters(json: String): List<Chapter> {
            val arr = JSONArray(json)
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Chapter(
                    id = o.getString("id"),
                    mangaId = o.getString("mangaId"),
                    chapterNumber = o.getDouble("number").toFloat(),
                    title = if (o.has("title")) o.getString("title") else null,
                    releaseDate = if (o.has("date")) o.getString("date") else null,
                    url = o.optString("url", "")
                )
            }
        }
    }
}

/** A chapter in the Downloads list; [chapter] is null when its details were not kept. */
data class DownloadedChapter(val key: String, val chapter: Chapter?, val state: DownloadState, val bytes: Long)

/** A title in the Downloads list; the ids are null when they could not be recovered. */
data class DownloadedTitle(
    val folder: String,
    val sourceId: String?,
    val mangaId: String?,
    val chapters: List<DownloadedChapter>
)

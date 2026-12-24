package com.mangapill.app.data.imports

import androidx.room.withTransaction
import com.mangapill.app.data.ErrorReporter
import com.mangapill.app.data.appScope
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.MangaStatus
import com.mangapill.app.data.repository.normalizeTitle
import com.mangapill.app.data.scraper.LocalScraper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** One file the reader picked. [name] and [size] may ask the app that owns the file. */
interface ImportSource {
    fun name(): String
    /** In bytes; -1 when unknown. */
    fun size(): Long
    fun open(): InputStream
    /** Called once the import is done with the file, whether it worked or not. */
    fun release() {}
}

data class ImportError(val file: String, val reason: String)

/** The batch of files being imported, or the last one until it is dismissed. */
data class ImportStatus(
    val running: Boolean = false,
    val files: Int = 0,
    /** Which file is being imported, from 1. */
    val index: Int = 0,
    val current: String = "",
    /** How far the current file's pages are; null while the file is being copied. */
    val progress: Float? = null,
    val added: Int = 0,
    val alreadyThere: Int = 0,
    val errors: List<ImportError> = emptyList(),
    val cancelled: Boolean = false
)

/** One imported file: a volume or chapter, its pages numbered in [folder]. */
data class LocalBook(
    val id: String,
    val seriesId: String,
    val series: String,
    val volume: Float?,
    val chapter: Float?,
    /** The file's name without its extension. */
    val fileName: String,
    val pages: List<String>,
    val bytes: Long,
    val importedAt: Long,
    val folder: File
) {
    val pageFiles: List<File> get() = pages.map { File(folder, it) }
}

/** The imported books of one series, in reading order. */
data class LocalTitle(val seriesId: String, val name: String, val books: List<LocalBook>) {
    val bytes: Long get() = books.sumOf { it.bytes }
    val cover: File get() = books.first().pageFiles.first()

    /** As the chapter list: newest first, like every source's. */
    fun chapters(): List<Chapter> {
        val own = books.map { it.chapter ?: it.volume }
        // The numbers in the names, when they count upwards; otherwise simply 1, 2, 3.
        val usable = own.all { it != null && it > 0f } && own.zipWithNext().all { (a, b) -> a!! < b!! }
        val labels = books.map(::label)
        return books.mapIndexed { i, book ->
            val label = labels[i]
            val name = if (labels.count { it == label } > 1) "$label (${book.fileName})" else label
            Chapter(book.id, seriesId, if (usable) own[i]!! else (i + 1).toFloat(), name)
        }.asReversed()
    }

    private fun label(book: LocalBook): String = when {
        book.volume != null && book.chapter != null -> "Vol. ${number(book.volume)} · Ch. ${number(book.chapter)}"
        book.volume != null -> "Volume ${number(book.volume)}"
        book.chapter != null -> "Chapter ${number(book.chapter)}"
        else -> book.fileName
    }

    private fun number(n: Float) = if (n % 1f == 0f) n.toInt().toString() else n.toString()
}

/**
 * The reader's own comic files, copied into app storage under [root]: one folder per book with its
 * pages and [BOOK]. A book is put together in a staging folder and moved into place in one step, so a
 * failed or killed import leaves nothing behind. Each series also has a row in the mangas table, so
 * History, My List and reading progress work as for any title.
 *
 * Nothing here leaves the device: ids are fingerprints, and sync, backups and error reports skip them.
 */
class LocalLibrary(
    private val root: File,
    private val db: AppDatabase,
    private val scope: CoroutineScope = appScope("import", Dispatchers.IO),
    private val limits: ImportLimits = ImportLimits(),
    private val freeSpace: () -> Long = { root.apply { mkdirs() }.usableSpace }
) {
    private val books = File(root, "books")
    private val staging = File(root, "staging")
    private val pendingMark = File(root, "pending")

    /** One change to the stored books and their rows at a time. */
    private val lock = Mutex()

    private val _status = MutableStateFlow(ImportStatus())
    val status: StateFlow<ImportStatus> = _status

    private val _version = MutableStateFlow(0)
    /** Goes up whenever a book is added or removed. */
    val version: StateFlow<Int> = _version

    /** Called after books are added or removed. */
    @Volatile
    var onChanged: () -> Unit = {}

    private val queue = ArrayDeque<ImportSource>()
    private var worker: Job? = null
    private var current: Job? = null
    private var stagingCleared = false

    // ---- Reading what is stored ----------------------------------------------------------------

    suspend fun titles(): List<LocalTitle> = withContext(Dispatchers.IO) {
        scan().groupBy { it.seriesId }.map { (id, list) -> title(id, list) }.sortedBy { it.name.lowercase() }
    }

    suspend fun title(seriesId: String): LocalTitle? = withContext(Dispatchers.IO) {
        scan().filter { it.seriesId == seriesId }.takeIf { it.isNotEmpty() }?.let { title(seriesId, it) }
    }

    suspend fun book(bookId: String): LocalBook? = withContext(Dispatchers.IO) {
        if (BOOK_ID.matches(bookId)) load(File(books, bookId)) else null
    }

    private fun title(seriesId: String, list: List<LocalBook>): LocalTitle {
        // Volumes first, then single chapters, then what has no number; each kind in number order.
        val ordered = list.sortedWith(
            compareBy<LocalBook>(
                { if (it.chapter != null) 1 else if (it.volume != null) 0 else 2 },
                { it.chapter ?: it.volume ?: 0f },
                { it.volume ?: 0f }
            ).thenComparator { a, b -> naturalOrder.compare(a.fileName, b.fileName) }.thenBy { it.id }
        )
        return LocalTitle(seriesId, list.minBy { it.importedAt }.series, ordered)
    }

    private fun scan(): List<LocalBook> = books.listFiles().orEmpty().mapNotNull(::load)

    /** The book in [folder], or null when it is not whole. */
    private fun load(folder: File): LocalBook? = runCatching {
        val o = JSONObject(File(folder, BOOK).readText())
        val pages = o.getJSONArray("pages").let { a -> (0 until a.length()).map { a.getString(it) } }
        if (pages.isEmpty() || pages.any { !PAGE.matches(it) || File(folder, it).length() == 0L }) return null
        LocalBook(
            id = folder.name,
            seriesId = o.getString("seriesId"),
            series = o.getString("series"),
            volume = o.optDouble("volume").takeIf { !it.isNaN() }?.toFloat(),
            chapter = o.optDouble("chapter").takeIf { !it.isNaN() }?.toFloat(),
            fileName = o.getString("name"),
            pages = pages,
            bytes = o.optLong("bytes"),
            importedAt = o.optLong("importedAt"),
            folder = folder
        )
    }.getOrNull()

    // ---- Importing -----------------------------------------------------------------------------

    /** Imports [sources] one after another in the background; a second call joins the queue. */
    fun import(sources: List<ImportSource>) {
        if (sources.isEmpty()) return
        synchronized(queue) {
            if (worker == null) _status.value = ImportStatus()
            queue.addAll(sources)
            _status.update { it.copy(running = true, files = it.files + sources.size, cancelled = false) }
            if (worker == null) worker = scope.launch { drain() }
        }
    }

    /** Stops the file being imported and drops the ones waiting. Books already added stay. */
    fun cancel() {
        synchronized(queue) {
            if (worker == null) return
            queue.forEach { it.release() }
            queue.clear()
            _status.update { it.copy(cancelled = true) }
            current?.cancel()
        }
    }

    /** Clears the report of a finished import. */
    fun dismiss() {
        synchronized(queue) { if (worker == null) _status.value = ImportStatus() }
    }

    private suspend fun drain() = coroutineScope {
        while (true) {
            var source: ImportSource? = null
            var job: Job? = null
            synchronized(queue) {
                val next = queue.removeFirstOrNull()
                if (next == null) {
                    pendingMark.delete()
                    worker = null
                    current = null
                    _status.update { it.copy(running = false, current = "", progress = null) }
                } else {
                    source = next
                    job = launch(start = CoroutineStart.LAZY) { importOne(next) }.also { current = it }
                }
            }
            val running = job ?: break
            running.join()
            source?.release()
        }
    }

    // Whatever one file does wrong is told for that file; the others are still imported.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun importOne(source: ImportSource) {
        var name = "File"
        try {
            name = source.name()
            // Left behind only if the app is killed mid-import; [reconcile] then says so.
            runCatching { root.mkdirs(); pendingMark.writeText(name) }
            _status.update { it.copy(index = it.index + 1, current = name, progress = null) }
            val added = add(source, name)
            _status.update { if (added) it.copy(added = it.added + 1) else it.copy(alreadyThere = it.alreadyThere + 1) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImportException) {
            fail(name, e.message.orEmpty())
        } catch (e: SecurityException) {
            fail(name, "The file could not be opened. Pick it again.")
        } catch (e: IOException) {
            fail(name, if (freeSpace() < limits.reserveBytes) ComicArchive.NO_SPACE else "The file could not be read. Pick it again.")
        } catch (e: Exception) {
            // Only the kind of failure: its message may hold the file's name.
            ErrorReporter.report("import", "Import failed: ${e.javaClass.simpleName}")
            fail(name, "Something went wrong with this file.")
        }
    }

    private fun fail(file: String, reason: String) = _status.update { it.copy(errors = it.errors + ImportError(file, reason)) }

    /** True when the book was added; false when these very pages are already here. */
    private suspend fun add(source: ImportSource, fileName: String): Boolean {
        clearStaging()
        val parsed = BookNames.parse(fileName)
        val work = File(staging, UUID.randomUUID().toString())
        try {
            if (!work.mkdirs()) throw ImportException(ComicArchive.NO_SPACE)
            val archive = File(work, "source.zip")
            copy(source, fileName, archive)
            val folder = File(work, "book")
            val extracted = ComicArchive.extract(archive, folder, limits, freeSpace) { done, total ->
                _status.update { it.copy(progress = done.toFloat() / total) }
            }
            archive.delete()
            val seriesId = "lt-" + fingerprint(normalizeTitle(parsed.series))
            val id = "lb-" + fingerprint("$seriesId|${parsed.name.lowercase()}|${extracted.digest}")
            File(folder, BOOK).writeText(
                JSONObject()
                    .put("seriesId", seriesId).put("series", parsed.series)
                    .putOpt("volume", parsed.volume?.toDouble()).putOpt("chapter", parsed.chapter?.toDouble())
                    .put("name", parsed.name).put("pages", JSONArray(extracted.pages))
                    .put("bytes", extracted.bytes).put("importedAt", System.currentTimeMillis())
                    .toString()
            )
            // The last chance to cancel: from here the book goes in whole.
            kotlin.coroutines.coroutineContext.ensureActive()
            return withContext(NonCancellable) {
                lock.withLock {
                    val target = File(books, id)
                    if (load(target) != null) {
                        syncRow(seriesId)
                        false
                    } else {
                        target.deleteRecursively()
                        books.mkdirs()
                        if (!folder.renameTo(target)) throw ImportException("The book could not be saved.")
                        syncRow(seriesId)
                        changed()
                        true
                    }
                }
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun copy(source: ImportSource, fileName: String, target: File) {
        val size = source.size()
        if (size > limits.maxArchiveBytes) throw ImportException("The file is too large.")
        if (size > freeSpace() - limits.reserveBytes) throw ImportException(ComicArchive.NO_SPACE)
        source.open().use { input ->
            val head = ByteArray(ComicArchive.HEAD_BYTES)
            var have = 0
            while (have < head.size) {
                val n = input.read(head, have, head.size - have)
                if (n < 0) break
                have += n
            }
            ComicArchive.refusal(head.copyOf(have), fileName)?.let { throw ImportException(it) }
            target.outputStream().use { out ->
                out.write(head, 0, have)
                val buffer = ByteArray(BUFFER)
                var total = have.toLong()
                var checked = 0L
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limits.maxArchiveBytes) throw ImportException("The file is too large.")
                    out.write(buffer, 0, n)
                    if (total - checked >= SPACE_CHECK_BYTES) {
                        checked = total
                        if (freeSpace() < limits.reserveBytes) throw ImportException(ComicArchive.NO_SPACE)
                    }
                }
            }
        }
    }

    // ---- Removing ------------------------------------------------------------------------------

    /** Removes one book, its ticks and its pages; the title goes with its last book. */
    suspend fun deleteBook(bookId: String): Boolean = removing {
        lock.withLock {
            val book = book(bookId) ?: return@withLock
            // The files go first: that is what frees space, and a full phone may refuse the rows.
            remove(listOf(book.folder))
            val key = key(book.seriesId)
            val dao = db.historyDao()
            db.withTransaction {
                dao.deleteOneChapter(key, bookId)
                val place = dao.getHistoryOnce(key)
                if (place?.chapterId == bookId) {
                    // Resume from the book read last of those that stay.
                    val next = dao.getChapterRows(key).maxByOrNull { it.lastReadAt }
                    if (next == null) {
                        dao.deletePlace(key)
                    } else {
                        dao.upsertHistory(
                            place.copy(
                                chapterId = next.chapterId, chapterNumber = next.chapterNumber,
                                lastReadPage = next.lastReadPage, scrollPercentage = next.scrollPercentage
                            )
                        )
                    }
                }
            }
            syncRow(book.seriesId)
            changed()
        }
    }

    /** Removes a title with every book, its place in My List and its history. */
    suspend fun deleteTitle(seriesId: String): Boolean = removing {
        lock.withLock {
            remove(scan().filter { it.seriesId == seriesId }.map { it.folder })
            changed()
            forget(seriesId)
        }
    }

    /** False when something could not be removed, with the reason reported. */
    @Suppress("TooGenericExceptionCaught") // A full or locked database must not crash the app.
    private suspend fun removing(block: suspend () -> Unit): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        try {
            block()
            true
        } catch (e: Exception) {
            ErrorReporter.report("import", "Delete failed: ${e.javaClass.simpleName}", e)
            false
        }
    }

    /** Moved out of the library first, so a half-deleted book is never listed. */
    private fun remove(folders: List<File>) {
        clearStaging()
        staging.mkdirs()
        folders.forEach {
            val gone = File(staging, UUID.randomUUID().toString())
            if (it.renameTo(gone)) gone.deleteRecursively() else it.deleteRecursively()
        }
    }

    private suspend fun forget(seriesId: String) = db.withTransaction {
        val key = key(seriesId)
        db.historyDao().deleteHistory(key)
        db.bookmarkDao().deleteBookmark(key)
        db.mangaDao().deleteManga(key)
    }

    /** The title's row, as History and My List show it; removed with the last book. */
    private suspend fun syncRow(seriesId: String) {
        val title = title(seriesId) ?: return forget(seriesId)
        renumber(key(seriesId), title)
        db.mangaDao().insertManga(
            MangaEntity(
                id = key(seriesId),
                title = title.name,
                slug = seriesId,
                coverImage = android.net.Uri.fromFile(title.cover).toString(),
                synopsis = "Imported from your files.",
                status = MangaStatus.UNKNOWN.name,
                rating = 0f,
                genresCsv = "",
                sourceId = LocalScraper.ID,
                latestChapterNumber = title.chapters().first().chapterNumber
            )
        )
    }

    /**
     * Saved progress carries chapter numbers, and those of a title can change when a book is added or
     * removed. They are rewritten to match, so "continue" keeps pointing at the right book.
     */
    private suspend fun renumber(key: String, title: LocalTitle) {
        val numbers = title.chapters().associate { it.id to it.chapterNumber }
        val dao = db.historyDao()
        db.withTransaction {
            dao.getChapterRows(key).forEach { row ->
                val number = numbers[row.chapterId] ?: return@forEach
                if (number != row.chapterNumber) dao.upsertChapterProgress(row.copy(chapterNumber = number))
            }
            dao.getHistoryOnce(key)?.let { place ->
                val number = numbers[place.chapterId]
                if (number != null && number != place.chapterNumber) dao.upsertHistory(place.copy(chapterNumber = number))
            }
        }
    }

    /** At app start: clears what a killed import left, and gives every stored series its row back. */
    suspend fun reconcile() = withContext(Dispatchers.IO) {
        synchronized(queue) {
            if (worker == null && pendingMark.isFile) {
                val name = runCatching { pendingMark.readText() }.getOrDefault("").ifBlank { "Your files" }
                _status.value = ImportStatus(
                    files = 1,
                    errors = listOf(ImportError(name, "The import was interrupted. Pick this file and any after it again."))
                )
                pendingMark.delete()
            }
        }
        clearStaging()
        lock.withLock {
            scan().map { it.seriesId }.distinct().forEach { syncRow(it) }
        }
    }

    /** Once per run, before anything of this run is put there. */
    @Synchronized
    private fun clearStaging() {
        if (stagingCleared) return
        staging.deleteRecursively()
        stagingCleared = true
    }

    private fun changed() {
        _version.update { it + 1 }
        onChanged()
    }

    private fun key(seriesId: String) = "${LocalScraper.ID}:$seriesId"

    private fun fingerprint(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    private companion object {
        const val BOOK = "book.json"
        const val BUFFER = 64 * 1024
        const val SPACE_CHECK_BYTES = 8L shl 20
        val BOOK_ID = Regex("lb-[0-9a-f]{16}")
        val PAGE = Regex("""\d{4,}\.[a-z]+""")
    }
}

package com.mangapill.app.data.imports

import com.mangapill.app.data.download.ChapterDownloads
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/** Why a file was not imported, in words for the reader. */
class ImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** What one import may take, so a broken or hostile file cannot fill the phone. */
data class ImportLimits(
    val maxArchiveBytes: Long = 2L shl 30,
    val maxEntries: Int = 5_000,
    val maxPages: Int = 2_000,
    val maxPageBytes: Long = 50L shl 20,
    val maxBookBytes: Long = 2L shl 30,
    /** Space always left free on the phone. */
    val reserveBytes: Long = 100L shl 20
)

/** The pages taken out of an archive, and a fingerprint of what is in them. */
internal data class Extracted(val pages: List<String>, val bytes: Long, val digest: String)

/**
 * Takes the pictures out of a CBZ or ZIP file. Names inside the archive are only used to order the
 * pages: the files written are numbered here, so no entry can write outside [extract]'s folder.
 */
internal object ComicArchive {

    const val NO_SPACE = "Not enough free space on this phone."
    private const val NOT_A_ZIP = "This is not a CBZ or ZIP file."
    private const val DAMAGED = "The file is damaged or could not be opened."
    private val PICTURES = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
    private const val BUFFER = 64 * 1024

    /** How much of a file [refusal] looks at. */
    const val HEAD_BYTES = 4

    /** Why a file starting with [head] cannot be imported; null when it is a ZIP. */
    fun refusal(head: ByteArray, fileName: String): String? {
        val start = String(head, Charsets.ISO_8859_1)
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return when {
            start.startsWith("PK") -> null
            start.startsWith("Rar!") -> "RAR and CBR files are not supported. Convert it to CBZ or ZIP."
            start.startsWith("%PDF") -> "PDF files are not supported. Only CBZ and ZIP comics can be imported."
            start.startsWith("7z") -> "7-Zip files are not supported. Convert it to CBZ or ZIP."
            extension == "cbr" || extension == "rar" -> "RAR and CBR files are not supported. Convert it to CBZ or ZIP."
            extension == "pdf" -> "PDF files are not supported. Only CBZ and ZIP comics can be imported."
            else -> NOT_A_ZIP
        }
    }

    /** Whether an entry is a page: a picture, and not one of the hidden files some computers add. */
    fun isPage(entryName: String): Boolean {
        // Some archivers write "./001.jpg": that dot is the folder itself, not a hidden file.
        val parts = entryName.split('/', '\\').filter { it != "." }.ifEmpty { return false }
        if (parts.any { it.startsWith(".") || it.equals("__MACOSX", ignoreCase = true) }) return false
        return parts.last().substringAfterLast('.', "").lowercase() in PICTURES
    }

    /** Writes the pages of [zip] into the empty folder [into], in natural name order. */
    suspend fun extract(
        zip: File,
        into: File,
        limits: ImportLimits,
        freeSpace: () -> Long,
        onPage: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Extracted = open(zip).use { archive ->
        if (archive.size() > limits.maxEntries) throw ImportException("There are too many files inside (more than ${limits.maxEntries}).")
        val entries = archive.entries().asSequence().filter { !it.isDirectory && isPage(it.name) }
            .sortedWith { a, b -> pathOrder.compare(a.name, b.name) }.toList()
        if (entries.isEmpty()) throw ImportException("No pictures found inside (jpg, png, webp, gif or avif).")
        if (entries.size > limits.maxPages) throw ImportException("There are too many pages (more than ${limits.maxPages}).")
        // What the archive says it holds. It may lie, so what is actually written is counted too.
        val declared = entries.sumOf { it.size.coerceIn(0L, limits.maxBookBytes + 1) }
        if (declared > limits.maxBookBytes) throw ImportException("The book is too large.")
        if (declared > freeSpace() - limits.reserveBytes) throw ImportException(NO_SPACE)

        if (!into.mkdirs() && !into.isDirectory) throw ImportException(NO_SPACE)
        val digest = MessageDigest.getInstance("SHA-256")
        val pages = ArrayList<String>(entries.size)
        var total = 0L
        entries.forEachIndexed { i, entry ->
            coroutineContext.ensureActive()
            val extension = entry.name.substringAfterLast('.').lowercase()
            val name = "%04d.%s".format(java.util.Locale.ROOT, i + 1, extension)
            val page = File(into, name)
            total += write(archive, entry, page, digest, minOf(limits.maxPageBytes, limits.maxBookBytes - total))
            if (freeSpace() < limits.reserveBytes) throw ImportException(NO_SPACE)
            if (!ChapterDownloads.isImage(page)) throw ImportException("Page ${i + 1} is not a picture. The file is damaged or password-protected.")
            pages += name
            onPage(i + 1, entries.size)
        }
        Extracted(pages, total, digest.digest().joinToString("") { "%02x".format(it) })
    }

    private fun open(zip: File): ZipFile = try {
        // Names written in an older encoding: only their digits matter for the order.
        runCatching { ZipFile(zip) }.recoverCatching { if (it is ZipException) ZipFile(zip, Charsets.ISO_8859_1) else throw it }.getOrThrow()
    } catch (e: IOException) {
        throw ImportException(DAMAGED, e)
    } catch (e: IllegalArgumentException) {
        throw ImportException(DAMAGED, e)
    }

    /** One entry into [target], refused past [limit] bytes however small the archive says it is. */
    private fun write(archive: ZipFile, entry: ZipEntry, target: File, digest: MessageDigest, limit: Long): Long {
        val input: InputStream = try {
            archive.getInputStream(entry) ?: throw ImportException(DAMAGED)
        } catch (e: ZipException) {
            throw ImportException(DAMAGED, e)
        }
        var written = 0L
        input.use { stream ->
            target.outputStream().use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = try {
                        stream.read(buffer)
                    } catch (e: IOException) {
                        throw ImportException(DAMAGED, e)
                    }
                    if (n < 0) break
                    written += n
                    if (written > limit) throw ImportException("A page or the whole book is too large.")
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                }
            }
        }
        return written
    }
}

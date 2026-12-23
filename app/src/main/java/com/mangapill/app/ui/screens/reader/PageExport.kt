package com.mangapill.app.ui.screens.reader

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.mangapill.app.data.download.ChapterDownloads
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.scraper.BaseScraper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

/** One page of a chapter as a picture file, for sharing or keeping. */
internal object PageExport {

    /**
     * The page's picture under cacheDir/shared, named [name] plus its real type. Taken from the
     * downloaded chapter or the image cache when it is there, fetched otherwise.
     */
    @OptIn(ExperimentalCoilApi::class)
    suspend fun file(context: Context, page: PageImage, name: String): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        // Only the page being shared now is kept.
        dir.listFiles()?.forEach { it.delete() }
        val part = File(dir, "page.part")
        val url = page.imageUrl
        if (url.startsWith("file:")) {
            File(Uri.parse(url).path ?: throw IOException("The page is missing")).copyTo(part, overwrite = true)
        } else {
            val cached = context.imageLoader.diskCache?.openSnapshot(url)?.use {
                it.data.toFile().copyTo(part, overwrite = true)
                true
            }
            if (cached != true) fetch(page, part)
        }
        if (!ChapterDownloads.isImage(part)) throw IOException("That page is not a picture")
        val target = File(dir, safeName(name) + "." + extension(part))
        if (!part.renameTo(target)) throw IOException("Could not prepare the page")
        target
    }

    private fun fetch(page: PageImage, target: File) {
        val request = Request.Builder().url(page.imageUrl)
            .header("User-Agent", BaseScraper.imageUserAgent(java.net.URI(page.imageUrl).host.orEmpty()))
            .apply { page.referer?.let { header("Referer", it) } }
            .build()
        BaseScraper.sharedClient.newCall(request).execute().use { response ->
            val body = response.body
            if (!response.isSuccessful || body == null) throw IOException("The page could not be loaded")
            target.outputStream().use { body.byteStream().copyTo(it) }
        }
    }

    fun safeName(name: String): String =
        name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(80).ifEmpty { "page" }

    private fun extension(file: File): String {
        val head = ByteArray(12)
        file.inputStream().use { it.read(head) }
        val text = String(head, Charsets.ISO_8859_1)
        return when {
            text.startsWith("\u0089PNG") -> "png"
            text.startsWith("GIF8") -> "gif"
            text.startsWith("RIFF") -> "webp"
            text.startsWith("BM") -> "bmp"
            text.drop(4).startsWith("ftypavif") -> "avif"
            text.drop(4).startsWith("ftyp") -> "heic"
            else -> "jpg"
        }
    }

    fun mimeType(file: File): String = when (file.extension) {
        "jpg" -> "image/jpeg"
        else -> "image/${file.extension}"
    }

    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(mimeType(file))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        return Intent.createChooser(send, "Share page")
    }

    /** True from Android 10, where an app may add its own pictures to the gallery without a permission. */
    val canSaveToGallery: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Adds [file] to Pictures/Mangapill (Android 10 and later). */
    suspend fun saveToGallery(context: Context, file: File) = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw IOException("Choose where to save the page")
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType(file))
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Mangapill")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not save the page")
        try {
            write(context, file, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Copies [file] to the place the reader chose (before Android 10). */
    suspend fun saveTo(context: Context, file: File, uri: Uri) = withContext(Dispatchers.IO) { write(context, file, uri) }

    private fun write(context: Context, file: File, uri: Uri) {
        val out = context.contentResolver.openOutputStream(uri) ?: throw IOException("Could not save the page")
        out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
    }
}

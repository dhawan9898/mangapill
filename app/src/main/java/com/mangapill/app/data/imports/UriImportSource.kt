package com.mangapill.app.data.imports

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream

/** A file picked with the system file picker. */
class UriImportSource(private val resolver: ContentResolver, private val uri: Uri) : ImportSource {

    init {
        // Kept until the file is done: the import outlives the screen that was given access.
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private val info: Pair<String, Long> by lazy {
        val asked = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (!it.moveToFirst()) return@use null
                it.getString(0).orEmpty() to if (it.isNull(1)) -1L else it.getLong(1)
            }
        }.getOrNull()
        val name = asked?.first?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        name to (asked?.second ?: -1L)
    }

    override fun name(): String = info.first

    override fun size(): Long = info.second

    override fun open(): InputStream = resolver.openInputStream(uri) ?: throw IOException("The file could not be opened")

    override fun release() {
        runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}

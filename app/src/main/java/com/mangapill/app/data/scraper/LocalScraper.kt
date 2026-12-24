package com.mangapill.app.data.scraper

import android.net.Uri
import com.mangapill.app.data.imports.LocalLibrary
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.MangaStatus
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.model.SearchFilters

/**
 * "On this device": the comic files the reader imported, shown through the same details page and
 * reader as any source. It uses no network and is not among [SourceRegistry.all], so it is never
 * searched, switched off remotely, cooled down or used to look a title up.
 */
class LocalScraper(private val library: LocalLibrary) : BaseScraper() {
    override val sourceId = ID
    override val sourceName = NAME
    override val baseUrl = ""
    override val imageReferer: String? get() = null
    override val pageUrlTtlMs = 0L

    override fun supports(filters: SearchFilters) = false
    override suspend fun search(filters: SearchFilters): List<Manga> = emptyList()
    override suspend fun getPopular(): List<Manga> = emptyList()
    override suspend fun getLatestUpdates(): List<Manga> = emptyList()

    override suspend fun getMangaDetails(sourceMangaId: String): Manga {
        val title = library.title(sourceMangaId) ?: throw ScraperException(GONE)
        return Manga(
            id = title.seriesId,
            title = title.name,
            slug = title.seriesId,
            coverImage = Uri.fromFile(title.cover).toString(),
            synopsis = "Imported from your files.",
            status = MangaStatus.UNKNOWN,
            sourceId = ID,
            latestChapterNumber = title.chapters().first().chapterNumber
        )
    }

    override suspend fun getChapterList(sourceMangaId: String): List<Chapter> =
        library.title(sourceMangaId)?.chapters() ?: throw ScraperException(GONE)

    override suspend fun getChapterPages(sourceChapterId: String): List<PageImage> {
        val book = library.book(sourceChapterId) ?: throw ScraperException("This book is no longer on this device.")
        return book.pageFiles.mapIndexed { i, file -> PageImage(i + 1, Uri.fromFile(file).toString()) }
    }

    companion object {
        const val ID = "local"
        const val NAME = "On this device"
        private const val GONE = "This title is no longer on this device."

        /** Ids of imported titles and books: fingerprints of the reader's files, which stay on the phone. */
        val PRIVATE_ID = Regex("""\bl[tb]-[0-9a-f]{16}\b""")

        /** Whether [key] (sourceId:mangaId) is an imported title. */
        fun isLocalKey(key: String): Boolean = key.startsWith("$ID:")
    }
}

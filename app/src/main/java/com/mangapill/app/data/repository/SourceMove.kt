package com.mangapill.app.data.repository

import androidx.room.withTransaction
import com.mangapill.app.data.local.BookmarkEntity
import com.mangapill.app.data.local.ChapterProgressEntity
import com.mangapill.app.data.local.ReadMarkEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.SearchFilters
import com.mangapill.app.data.scraper.SourceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val SEARCH_TIMEOUT_MS = 15_000L
private const val PER_SOURCE = 3

/** A title on another source that a series could be moved to. [match] is 100 for the same name. */
data class MoveCandidate(val manga: Manga, val sourceName: String, val match: Int)

// A source that fails to search simply offers nothing.
@Suppress("TooGenericExceptionCaught", "SwallowedException")
/** What the other sources have for [query], the closest names to [title] first. */
suspend fun MangaRepository.findMoveCandidates(title: Manga, query: String): List<MoveCandidate> = coroutineScope {
    val keys = (ChapterMirror.titleKeys(title) + ChapterMirror.matchKey(query)).distinct()
    moveTargets(title.sourceId).map { source ->
        async {
            val hits = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                try {
                    source.search(SearchFilters(query.trim()))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            }.orEmpty()
            hits.map { MoveCandidate(it, SourceRegistry.name(source.sourceId), ChapterMirror.score(it.title, keys)) }
                .sortedByDescending { it.match }.take(PER_SOURCE)
        }
    }.awaitAll().flatten().sortedByDescending { it.match }
}

/** The chapters the new source itself lists for a candidate (newest first). */
suspend fun MangaRepository.chaptersOf(candidate: Manga): List<Chapter> =
    ownChapterList(candidate.sourceId, candidate.id)

/**
 * Moves what was read of [from], and its place in My List, to [to]. Chapters are matched by number
 * ([chapters] is the new source's list, newest first), so this works even when the old source no
 * longer answers. The old entry leaves History and My List but keeps its ticks and downloads.
 * Returns false when nothing was changed.
 */
// The details are a nicety (the search hit will do), and a failed write is reported, never a crash.
@Suppress("TooGenericExceptionCaught", "SwallowedException")
suspend fun MangaRepository.moveSeries(from: Manga, to: Manga, chapters: List<Chapter>): Boolean = withContext(NonCancellable) {
    if (from.key == to.key || chapters.isEmpty()) return@withContext false
    // The details page has more to say than a search hit; the hit will do when it does not load.
    val details = try {
        getMangaDetails(to.sourceId, to.id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        to
    }
    val history = db.historyDao()
    val bookmarks = db.bookmarkDao()
    try {
        db.withTransaction {
            store(listOf(details.copy(coverImage = details.coverImage.ifBlank { to.coverImage })))
            moveProgress(from.key, to.key, chapters)
            bookmarks.getBookmarkOnce(from.key)?.let { saved ->
                if (bookmarks.getBookmarkOnce(to.key) == null) bookmarks.upsertBookmark(BookmarkEntity(to.key, saved.status, saved.addedAt))
                bookmarks.deleteBookmark(from.key)
            }
            leaveBehind(from.key)
        }
        carryReaderSettings(from.key, to.key)
        onLibraryChanged?.invoke()
        onHistoryChanged?.invoke()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        com.mangapill.app.data.ErrorReporter.report("library", "Could not move a series: ${e.message}", e)
        false
    }
}

/** Inside a transaction: writes [oldKey]'s progress under [newKey], on top of anything already there. */
private suspend fun MangaRepository.moveProgress(oldKey: String, newKey: String, chapters: List<Chapter>) {
    val dao = db.historyDao()
    val place = dao.getHistoryOnce(oldKey)
    val rows = dao.getChapterRows(oldKey)
    // Read before progress was kept per chapter, or on another device: what came before the place.
    val readBelow = dao.getReadMarkOnce(oldKey)?.readBelow ?: place?.chapterNumber?.takeIf { rows.isEmpty() }

    val there = dao.getChapterRows(newKey).associateBy { it.chapterId }
    for (row in rows) {
        val chapter = ChapterMirror.sameChapter(chapters, row.chapterNumber) ?: continue
        val old = there[chapter.id]
        if (old?.finished == true) continue
        dao.upsertChapterProgress(
            ChapterProgressEntity(
                newKey, chapter.id, chapter.chapterNumber, row.lastReadPage, row.scrollPercentage, row.finished,
                maxOf(row.lastReadAt, old?.lastReadAt ?: 0L)
            )
        )
    }
    if (readBelow != null) {
        dao.upsertReadMark(ReadMarkEntity(newKey, maxOf(readBelow, dao.getReadMarkOnce(newKey)?.readBelow ?: 0f)))
    }

    if (place == null) return
    val current = dao.getHistoryOnce(newKey)
    if (current != null && current.chapterNumber > place.chapterNumber) return
    // Stamped now: the move is the newest thing known, or an older synced entry would win it back.
    dao.upsertHistory(movedPlace(place, newKey, chapters).copy(lastReadAt = System.currentTimeMillis()))
}

/**
 * Inside a transaction: takes [key] out of History but keeps its ticks. The new source may not list
 * every chapter, and moving back must not find them gone.
 */
private suspend fun MangaRepository.leaveBehind(key: String) {
    val dao = db.historyDao()
    val place = dao.getHistoryOnce(key) ?: return
    if (dao.getChapterRows(key).isEmpty() && dao.getReadMarkOnce(key) == null) {
        // The ticks rested on the place alone.
        dao.upsertReadMark(ReadMarkEntity(key, place.chapterNumber))
        dao.upsertChapterProgress(
            ChapterProgressEntity(
                key, place.chapterId, place.chapterNumber, place.lastReadPage, place.scrollPercentage,
                place.scrollPercentage >= FINISHED_PERCENT, place.lastReadAt
            )
        )
    }
    dao.deletePlace(key)
}

/**
 * [place] on the new source: the chapter with the same number, else the nearest earlier one marked
 * finished (so the series continues with what follows), else the first chapter from the start.
 */
private fun movedPlace(place: ReadingHistoryEntity, newKey: String, chapters: List<Chapter>): ReadingHistoryEntity {
    ChapterMirror.sameChapter(chapters, place.chapterNumber)?.let {
        return place.copy(mangaId = newKey, chapterId = it.id, chapterNumber = it.chapterNumber)
    }
    val earlier = chapters.filter { it.chapterNumber < place.chapterNumber }.maxByOrNull { it.chapterNumber }
    val chapter = earlier ?: chapters.last()
    val percent = if (earlier != null) FINISHED_PERCENT else 0f
    return ReadingHistoryEntity(newKey, chapter.id, chapter.chapterNumber, 1, percent, place.lastReadAt)
}

/** The series keeps its reading direction and chapter order. */
private fun MangaRepository.carryReaderSettings(oldKey: String, newKey: String) {
    prefs.seriesReaderModes.value[oldKey]?.let { mode ->
        // Setting a series' mode also sets the default for new ones: put that back.
        val usual = prefs.readerMode.value
        prefs.setSeriesReaderMode(newKey, mode)
        prefs.setReaderMode(usual)
    }
    if (prefs.isOldestFirst(oldKey)) prefs.setOldestFirst(newKey, true)
}

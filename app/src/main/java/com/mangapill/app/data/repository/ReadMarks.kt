package com.mangapill.app.data.repository

import androidx.room.withTransaction
import com.mangapill.app.data.local.ChapterProgressEntity
import com.mangapill.app.data.local.ReadMarkEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ChapterProgress
import com.mangapill.app.data.model.ReadingHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** SQLite takes at most 999 values in one query. */
private const val QUERY_CHUNK = 500

/**
 * Marks [targets] (chapters of [chapters], the series' list, newest first) as read or unread by hand.
 * Returns false when it could not be saved.
 *
 * Marking read moves the place the series is continued from up to the furthest chapter marked;
 * marking unread the chapter the series stands at moves it back to the first one unmarked.
 */
// Started from a tap with nothing to catch a failure: a full disk must not close the app.
@Suppress("TooGenericExceptionCaught")
suspend fun MangaRepository.setRead(
    sourceId: String,
    mangaId: String,
    chapters: List<Chapter>,
    targets: List<Chapter>,
    read: Boolean
): Boolean = withContext(NonCancellable) {
    if (targets.isEmpty()) return@withContext true
    val k = "$sourceId:$mangaId"
    val dao = db.historyDao()
    try {
        db.withTransaction {
            val place = dao.getHistoryOnce(k)
            val rows = dao.getChapterRows(k).associateBy { it.chapterId }
            val before = SeriesProgress(
                place?.let { ReadingHistory(mangaId, it.chapterId, it.chapterNumber, it.lastReadPage, it.scrollPercentage, it.lastReadAt) },
                rows.values.map { ChapterProgress(it.chapterId, it.chapterNumber, it.lastReadPage, it.scrollPercentage, it.finished, it.lastReadAt) },
                dao.getReadMarkOnce(k)?.readBelow
            ).readIds(chapters)
            val targetIds = targets.mapTo(HashSet()) { it.id }
            val readNow = if (read) before + targetIds else before - targetIds

            // Every tick gets a row of its own, so none rests on a guess that unmarking would have to undo.
            chapters.filter { it.id in readNow }.forEach { chapter ->
                val row = rows[chapter.id]
                if (row?.finished == true) return@forEach
                dao.upsertChapterProgress(
                    ChapterProgressEntity(
                        k, chapter.id, chapter.chapterNumber, row?.lastReadPage ?: 1,
                        FINISHED_PERCENT, true, row?.lastReadAt ?: 0L
                    )
                )
            }
            if (!read) {
                // Also rows left under an earlier id of the same chapter (the source changed its ids).
                val listed = chapters.mapTo(HashSet()) { it.id }
                val numbers = targets.filter { it.chapterNumber > 0f }.mapTo(HashSet()) { it.chapterNumber }
                val gone = targetIds + rows.values.filter { it.chapterId !in listed && it.chapterNumber in numbers }.map { it.chapterId }
                gone.chunked(QUERY_CHUNK).forEach { dao.deleteChapterRows(k, it) }
            }
            // "Nothing below 0": the rows above now say all there is to say.
            dao.upsertReadMark(ReadMarkEntity(k, 0f))

            val now = System.currentTimeMillis()
            val placeChapter = place?.let { findChapter(chapters, it.chapterId, it.chapterNumber) }
            if (read) {
                // The list is newest first: the smallest position is the furthest chapter.
                val furthest = targets.minByOrNull { chapters.indexOf(it) } ?: return@withTransaction
                val moves = place == null || placeChapter == null && furthest.chapterNumber >= place.chapterNumber ||
                    placeChapter != null && chapters.indexOf(furthest) <= chapters.indexOf(placeChapter)
                if (moves) {
                    dao.upsertHistory(ReadingHistoryEntity(k, furthest.id, furthest.chapterNumber, 1, FINISHED_PERCENT, now))
                }
            } else if (placeChapter != null && placeChapter.id in targetIds) {
                val first = targets.maxByOrNull { chapters.indexOf(it) } ?: return@withTransaction
                dao.upsertHistory(ReadingHistoryEntity(k, first.id, first.chapterNumber, 1, 0f, now))
            }
        }
        onLibraryChanged?.invoke()
        onHistoryChanged?.invoke()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        com.mangapill.app.data.ErrorReporter.report("library", "Could not mark chapters: ${e.message}", e)
        false
    }
}

/**
 * The next [limit] chapters to read that are not read yet, in reading order, starting at [from] (the
 * chapter the series is continued with). [chapters] is newest first.
 */
fun unreadAhead(chapters: List<Chapter>, readIds: Set<String>, from: Chapter?, limit: Int = Int.MAX_VALUE): List<Chapter> {
    val ordered = chapters.asReversed()
    val start = ordered.indexOfFirst { it.id == from?.id }.coerceAtLeast(0)
    return ordered.asSequence().drop(start).filter { it.id !in readIds }.take(limit).toList()
}

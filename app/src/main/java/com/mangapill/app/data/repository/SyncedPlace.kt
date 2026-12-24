package com.mangapill.app.data.repository

import com.mangapill.app.data.local.ChapterProgressEntity
import com.mangapill.app.data.local.HistoryDao
import com.mangapill.app.data.local.ReadMarkEntity
import com.mangapill.app.data.local.ReadingHistoryEntity

/*
 * What a series' ticks rest on. A series with a place and nothing else (it came from another device)
 * counts everything before that place as read ([SeriesProgress.readIds]). That ends the moment it gets
 * a row or a mark of its own, so each writer of those has to settle it first.
 */

internal fun ReadingHistoryEntity.toChapterProgress() = ChapterProgressEntity(
    mangaId = mangaId,
    chapterId = chapterId,
    chapterNumber = chapterNumber,
    lastReadPage = lastReadPage,
    scrollPercentage = scrollPercentage,
    finished = scrollPercentage >= FINISHED_PERCENT,
    lastReadAt = lastReadAt
)

/** Inside a transaction: writes down what [mangaId]'s place alone stood for, if it has nothing else yet. */
internal suspend fun HistoryDao.settlePlace(mangaId: String) {
    val place = getHistoryOnce(mangaId) ?: return
    if (countChapterProgress(mangaId) > 0 || getReadMarkOnce(mangaId) != null) return
    upsertReadMark(ReadMarkEntity(mangaId, place.chapterNumber))
    upsertChapterProgress(place.toChapterProgress())
}

/**
 * Inside a transaction: takes over a [place] reached on another device. When everything up to the old
 * place was read here, the chapters in between were read there and are ticked too; when chapters were
 * skipped or unticked here, nothing but the place itself is assumed.
 */
internal suspend fun HistoryDao.arriveAt(place: ReadingHistoryEntity) {
    val id = place.mangaId
    val rows = getChapterRows(id)
    val mark = getReadMarkOnce(id)?.readBelow
    if (rows.isNotEmpty() || mark != null) {
        val before = getHistoryOnce(id)?.chapterNumber ?: rows.maxOfOrNull { it.chapterNumber } ?: 0f
        if (place.chapterNumber > before && readWithoutGaps(mark ?: 0f, rows, before)) {
            upsertReadMark(ReadMarkEntity(id, maxOf(place.chapterNumber, mark ?: 0f)))
        }
        val row = rows.firstOrNull { it.chapterId == place.chapterId }
        if (row == null || row.lastReadAt < place.lastReadAt) {
            upsertChapterProgress(place.toChapterProgress().let { it.copy(finished = it.finished || row?.finished == true) })
        }
    }
    upsertHistory(place)
}

/** True when the chapters opened, starting from [from], reach [to] without skipping a whole number. */
private fun readWithoutGaps(from: Float, rows: List<ChapterProgressEntity>, to: Float): Boolean {
    var reached = from
    for (number in rows.map { it.chapterNumber }.sorted()) {
        if (number > reached + 1f) break
        reached = maxOf(reached, number)
    }
    return reached >= to
}

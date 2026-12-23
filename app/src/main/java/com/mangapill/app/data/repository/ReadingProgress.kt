package com.mangapill.app.data.repository

import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ChapterProgress
import com.mangapill.app.data.model.ReadingHistory

/** Reading progress (0-100) from which a chapter counts as read to its end. */
internal const val FINISHED_PERCENT = 100f

/** What was read of one series. */
data class SeriesProgress(
    /** Where the series is resumed. */
    val place: ReadingHistory?,
    val chapters: List<ChapterProgress> = emptyList(),
    /** Chapters numbered below this were read before progress was kept per chapter. */
    val readBelow: Float? = null
) {
    /** Ids of the chapters in [list] that were read. */
    fun readIds(list: List<Chapter>): Set<String> {
        val listed = list.mapTo(HashSet()) { it.id }
        val ids = HashSet<String>()
        val numbers = HashSet<Float>()
        fun finished(id: String, number: Float) {
            // A chapter whose id is no longer listed (the source changed it, or the list now comes
            // from another source) is recognised by its number.
            if (id in listed) ids += id else if (number > 0f) numbers += number
        }
        chapters.forEach { if (it.finished) finished(it.chapterId, it.chapterNumber) }
        place?.let { if (it.scrollPercentage >= FINISHED_PERCENT) finished(it.chapterId, it.chapterNumber) }
        // No progress per chapter at all: the place came from another device.
        val below = readBelow ?: place?.chapterNumber?.takeIf { chapters.isEmpty() } ?: 0f
        return list.filter { it.id in ids || it.chapterNumber in numbers || it.chapterNumber < below }.mapTo(HashSet()) { it.id }
    }

    companion object {
        val NONE = SeriesProgress(null)
    }
}

enum class ResumeKind { START, RESUME, NEXT, CAUGHT_UP }

/** The chapter a series is continued with; [other] is a second place worth offering, if there is one. */
data class ResumeTarget(val chapter: Chapter, val kind: ResumeKind, val other: Chapter? = null)

/** [id] in [chapters] (newest first), or the chapter with the same [number] when the id is gone. */
internal fun findChapter(chapters: List<Chapter>, id: String, number: Float): Chapter? =
    chapters.firstOrNull { it.id == id } ?: ChapterMirror.sameChapter(chapters, number)

/** The chapter after [id] / [number] in [chapters] (newest first); null after the newest. */
internal fun chapterAfter(chapters: List<Chapter>, id: String, number: Float): Chapter? {
    val at = findChapter(chapters, id, number)
    if (at != null) return chapters.getOrNull(chapters.indexOf(at) - 1)
    return chapters.filter { it.chapterNumber > number }.minByOrNull { it.chapterNumber }
}

/** The chapter before [id] / [number] in [chapters] (newest first); null before the first. */
internal fun chapterBefore(chapters: List<Chapter>, id: String, number: Float): Chapter? {
    val at = findChapter(chapters, id, number)
    if (at != null) return chapters.getOrNull(chapters.indexOf(at) + 1)
    return chapters.filter { it.chapterNumber < number }.maxByOrNull { it.chapterNumber }
}

/** Where a series continues from one chapter: that chapter, or the next one once it is finished. */
private fun continueFrom(chapters: List<Chapter>, id: String, number: Float, finished: Boolean): Pair<Chapter, ResumeKind> {
    if (finished) chapterAfter(chapters, id, number)?.let { return it to ResumeKind.NEXT }
    val kind = if (finished) ResumeKind.CAUGHT_UP else ResumeKind.RESUME
    // Not listed any more, by id or by number: the nearest earlier chapter, never the first by default.
    val at = findChapter(chapters, id, number) ?: chapterBefore(chapters, id, number)
    return (at ?: chapters.last()) to kind
}

/**
 * The chapter to open for a series whose [chapters] (newest first) and [progress] are known. Null only
 * when there are no chapters.
 */
fun resumeTarget(chapters: List<Chapter>, progress: SeriesProgress): ResumeTarget? {
    if (chapters.isEmpty()) return null
    val place = progress.place ?: return ResumeTarget(chapters.last(), ResumeKind.START)
    val (chapter, kind) = continueFrom(chapters, place.chapterId, place.chapterNumber, place.scrollPercentage >= FINISHED_PERCENT)

    // An earlier chapter opened after the place and left half way, or the furthest chapter when the
    // reader has gone back: one more tap to get there, without guessing which of the two is meant.
    // Earlier and later go by the order of the list: numbering can restart in each volume.
    val at = chapters.indexOf(findChapter(chapters, place.chapterId, place.chapterNumber) ?: chapter)
    val opened = progress.chapters.mapNotNull { p ->
        findChapter(chapters, p.chapterId, p.chapterNumber)?.let { chapters.indexOf(it) to p }
    }
    val last = opened.maxByOrNull { it.second.lastReadAt }
        ?.takeIf { (i, p) -> i > at && p.scrollPercentage < FINISHED_PERCENT }
        ?.let { (i, _) -> chapters[i] }
    val furthest = opened.minByOrNull { it.first }
        ?.takeIf { (i, _) -> i < at }
        ?.let { (i, p) -> if (p.finished && i > 0) chapters[i - 1] else chapters[i] }
    val other = (last ?: furthest)?.takeIf { it.id != chapter.id }
    return ResumeTarget(chapter, kind, other)
}

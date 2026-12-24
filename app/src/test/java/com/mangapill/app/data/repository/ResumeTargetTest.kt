package com.mangapill.app.data.repository

import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ChapterProgress
import com.mangapill.app.data.model.ReadingHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeTargetTest {
    /** Newest first, as the sources list them. */
    private fun list(range: IntRange, prefix: String = "c") = range.reversed().map { Chapter("$prefix$it", "m", it.toFloat()) }
    private fun place(n: Int, percent: Float = 40f) = ReadingHistory("m", "c$n", n.toFloat(), 4, percent)
    private fun read(n: Int, percent: Float = 100f, at: Long = n.toLong()) =
        ChapterProgress("c$n", n.toFloat(), 1, percent, percent >= 100f, at)
    private fun numbers(ids: Set<String>) = ids.map { it.drop(1).toInt() }.sorted()

    @Test fun nothingReadStartsAtTheFirstChapter() =
        assertEquals(ResumeTarget(list(1..9).last(), ResumeKind.START), resumeTarget(list(1..9), SeriesProgress.NONE))

    @Test fun noChaptersNoTarget() = assertNull(resumeTarget(emptyList(), SeriesProgress(place(3))))

    @Test fun halfReadChapterIsResumed() {
        val t = resumeTarget(list(1..100), SeriesProgress(place(57)))!!
        assertEquals("c57" to ResumeKind.RESUME, t.chapter.id to t.kind)
    }

    @Test fun changedIdsAreFoundByNumber() {
        val t = resumeTarget(list(1..100, "new-"), SeriesProgress(place(57)))!!
        assertEquals("new-57", t.chapter.id)
    }

    @Test fun missingChapterFallsBackToTheNearestEarlierOne() {
        val chapters = list(1..100, "new-").filter { it.chapterNumber !in 55f..60f }
        assertEquals("new-54", resumeTarget(chapters, SeriesProgress(place(57)))!!.chapter.id)
        assertEquals("new-61", resumeTarget(chapters, SeriesProgress(place(57, 100f)))!!.chapter.id)
    }

    @Test fun finishedChapterOffersTheNext() {
        val t = resumeTarget(list(1..100), SeriesProgress(place(57, 100f)))!!
        assertEquals("c58" to ResumeKind.NEXT, t.chapter.id to t.kind)
    }

    @Test fun finishedNewestChapterIsCaughtUp() {
        val t = resumeTarget(list(1..57), SeriesProgress(place(57, 100f)))!!
        assertEquals("c57" to ResumeKind.CAUGHT_UP, t.chapter.id to t.kind)
    }

    @Test fun lookingBackOffersBothPlaces() {
        val t = resumeTarget(list(1..100), SeriesProgress(place(90), listOf(read(90, 40f, 1), read(1, 20f, 2))))!!
        assertEquals("c90" to "c1", t.chapter.id to t.other?.id)
    }

    @Test fun rereadingOffersTheFurthestChapterToo() {
        val t = resumeTarget(list(1..100), SeriesProgress(place(1, 100f), listOf(read(90, 100f, 1), read(1, 100f, 2))))!!
        assertEquals("c2" to "c91", t.chapter.id to t.other?.id)
    }

    @Test fun readingInOrderOffersOnePlace() =
        assertNull(resumeTarget(list(1..100), SeriesProgress(place(3), listOf(read(1), read(2), read(3, 40f))))!!.other)

    @Test fun numberingThatRestartsPerVolumeFollowsTheList() {
        val chapters = listOf("v2c2" to 2f, "v2c1" to 1f, "v1c2" to 2f, "v1c1" to 1f).map { Chapter(it.first, "m", it.second) }
        val done = ChapterProgress("v1c2", 2f, 1, 100f, true, 5)
        val p = SeriesProgress(ReadingHistory("m", "v1c2", 2f, 9, 100f), listOf(done))
        val t = resumeTarget(chapters, p)!!
        assertEquals("v2c1" to null, t.chapter.id to t.other)
        assertEquals(setOf("v1c2"), p.readIds(chapters))
    }

    @Test fun jumpingAheadDoesNotMarkTheChaptersBetween() {
        val p = SeriesProgress(place(30), listOf(read(1), read(30, 40f)))
        assertEquals(listOf(1), numbers(p.readIds(list(1..40))))
    }

    @Test fun ticksFromBeforeTheUpdateAreKept() {
        val p = SeriesProgress(place(1), listOf(read(5, 40f), read(1, 20f)), readBelow = 5f)
        assertEquals(listOf(1, 2, 3, 4), numbers(p.readIds(list(1..9))))
    }

    @Test fun placeFromAnotherDeviceMarksWhatCameBefore() =
        assertEquals(listOf(1, 2, 3), numbers(SeriesProgress(place(4)).readIds(list(1..9))))

    @Test fun ticksSurviveChangedIds() =
        assertEquals(setOf("n2"), SeriesProgress(place(3), listOf(read(2), read(3, 40f))).readIds(list(1..9, "n")))

    @Test fun neighboursOfAChapterThatIsNotListed() {
        val chapters = list(1..9, "n")
        assertEquals("n5" to "n3", chapterAfter(chapters, "gone", 4f)?.id to chapterBefore(chapters, "gone", 4f)?.id)
        assertEquals("n5" to "n4", chapterAfter(chapters, "gone", 4.5f)?.id to chapterBefore(chapters, "gone", 4.5f)?.id)
        assertNull(chapterAfter(chapters, "n9", 9f))
        assertNull(chapterBefore(chapters, "n1", 1f))
    }
}

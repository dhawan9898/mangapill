package com.mangapill.app.data.repository

import com.mangapill.app.data.model.Manga
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceMergeTest {
    private fun m(title: String, source: String) = Manga(id = "$source/$title", title = title, slug = title, coverImage = "", sourceId = source)

    @Test
    fun normalizeIgnoresCaseSpacesAndPunctuation() {
        assertEquals("sololeveling", normalizeTitle("Solo Leveling!"))
        assertEquals(normalizeTitle("solo-leveling"), normalizeTitle("SOLO  LEVELING"))
        assertEquals("", normalizeTitle(" -- "))
    }

    @Test
    fun onlyKnownLabelsAreIgnoredSoEditionsStay() {
        assertEquals(normalizeTitle("Solo Leveling"), normalizeTitle("Solo Leveling (Official) [Manhwa]"))
        assertEquals(2, interleaveSources(listOf(listOf(m("One Piece", "x"), m("One Piece (Official Colored)", "x")))).size)
    }

    @Test
    fun aSingleSourceKeepsItsOrderButLosesRepeatedEntries() {
        // The same entry twice would be the same lazy-list key twice: a crash on screen.
        val only = listOf(m("A", "x"), m("B", "x"), m("A", "x"))
        assertEquals(listOf("A", "B"), interleaveSources(listOf(only)).map { it.title })
    }

    @Test
    fun repeatedKeysAcrossListsAndBlankNamesAreHandled() {
        val a = listOf(m("!!!", "x"), m("A", "x"))
        val b = listOf(m("???", "y"), m("A", "x"))
        // Two symbol-only titles are different titles; the second "A" from x is the same entry.
        assertEquals(listOf("x/!!!", "y/???", "x/A"), interleaveSources(listOf(a, b)).map { it.id })
    }

    @Test
    fun chapterListsLoseRepeatedIds() {
        val c = { id: String, n: Float -> com.mangapill.app.data.model.Chapter(id, "m", n) }
        assertEquals(listOf("1", "2"), uniqueChapters(listOf(c("1", 1f), c("2", 2f), c("1", 1f))).map { it.id })
    }

    @Test
    fun sourcesAlternateSoEachIsNearTheTop() {
        val merged = interleaveSources(listOf(
            listOf(m("A1", "a"), m("A2", "a"), m("A3", "a")),
            listOf(m("B1", "b"), m("B2", "b"))
        ))
        assertEquals(listOf("A1", "B1", "A2", "B2", "A3"), merged.map { it.title })
    }

    @Test
    fun aTitleAnotherSourceAlreadyProvidedIsDropped() {
        val merged = interleaveSources(listOf(
            listOf(m("Solo Leveling", "a"), m("Berserk", "a")),
            listOf(m("solo-leveling", "b"), m("Vagabond", "b"))
        ))
        assertEquals(listOf("Solo Leveling", "Berserk", "Vagabond"), merged.map { it.title })
        // The first source to provide a title keeps it.
        assertEquals("a", merged.first().sourceId)
    }

    @Test
    fun emptyAndUnevenListsAreHandled() {
        assertEquals(emptyList<Manga>(), interleaveSources(listOf(emptyList(), emptyList())))
        assertEquals(listOf("B1", "B2"), interleaveSources(listOf(emptyList(), listOf(m("B1", "b"), m("B2", "b")))).map { it.title })
    }

    @Test
    fun theSameSeriesFromTwoSourcesKeepsTheMostRecentlyUpdated() {
        data class Row(val manga: Manga, val at: Long)
        val rows = listOf(Row(m("Solo Leveling", "x"), 5), Row(m("Other", "x"), 4), Row(m("solo-leveling", "y"), 9), Row(m("!!!", "x"), 1), Row(m("???", "y"), 2))
        val out = dedupeSeries(rows, { it.manga }, { it.at })
        assertEquals(listOf("Other", "solo-leveling", "!!!", "???"), out.map { it.manga.title })
    }

    @Test
    fun sameTitleTwiceInOneSourceAndBracketedSuffixesCountAsOne() {
        val only = listOf(m("Solo Leveling", "x").copy(id = "1"), m("Solo Leveling (Official)", "x").copy(id = "2"), m("Berserk", "x"))
        assertEquals(listOf("Solo Leveling", "Berserk"), interleaveSources(listOf(only)).map { it.title })
        assertEquals("official", normalizeTitle("(Official)"))
    }
}

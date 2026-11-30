package com.mangapill.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 3600 * 1000

    @Test
    fun aRecentBingeSteersMoreThanAnOldOrBarelyOpenedSeries() {
        assertTrue(Taste.readWeight(40f, now - day, now) > Taste.readWeight(1f, now - day, now))
        assertTrue(Taste.readWeight(40f, now - day, now) > Taste.readWeight(40f, now - 120 * day, now))
        assertTrue(Taste.readWeight(Float.NaN, now, now) > 0.0)
    }

    @Test
    fun genresRankByWeightedHistory() {
        val top = Taste.genreAffinity(
            listOf(
                listOf("fantasy", "action") to 1.6,
                listOf("fantasy", "romance") to 1.2,
                listOf("comedy", "comedy") to 0.3,
                listOf("drama") to Double.NaN
            ),
            limit = 2
        )
        assertEquals(listOf("fantasy", "action"), top)
    }

    @Test
    fun newChaptersNeedACaughtUpReaderAndAGrownSeries() {
        val (first, mark) = Taste.newChapters(100f, 100f, null)
        assertEquals(0, first)
        val (later, kept) = Taste.newChapters(100f, 103f, mark)
        assertEquals(3, later)
        assertEquals(100f, kept)
        assertEquals(0, Taste.newChapters(103f, 103f, kept).first)
        assertEquals(0, Taste.newChapters(40f, 103f, 100f).first)
        assertEquals(1, Taste.newChapters(101f, 101.5f, 101f).first)
    }
}

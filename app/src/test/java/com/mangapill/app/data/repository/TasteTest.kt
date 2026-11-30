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
}

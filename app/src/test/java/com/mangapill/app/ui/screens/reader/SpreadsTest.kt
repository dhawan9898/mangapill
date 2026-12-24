package com.mangapill.app.ui.screens.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class SpreadsTest {
    @Test fun pairsAfterACoverThatStandsAlone() {
        assertEquals(listOf(0..0, 1..2, 3..4, 5..5), spreads(6, emptySet(), coverAlone = true))
        assertEquals(listOf(0..1, 2..3, 4..4), spreads(5, emptySet(), coverAlone = false))
    }

    @Test fun aWidePageStandsAloneAndPairingCarriesOnAfterIt() {
        assertEquals(listOf(0..0, 1..1, 2..2, 3..4), spreads(5, setOf(2), coverAlone = true))
    }

    @Test fun findsTheSpreadOfAPageAndStaysInsideTheChapter() {
        val s = spreads(6, emptySet(), coverAlone = true)
        assertEquals(listOf(0, 1, 1, 2, 3), listOf(0, 1, 2, 3, 5).map { spreadOf(s, it) })
        assertEquals(3, spreadOf(s, 40))
        assertEquals(0, spreadOf(emptyList(), 0))
    }
}

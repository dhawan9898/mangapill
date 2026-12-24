package com.mangapill.app.ui

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.unit.Density
import com.mangapill.app.ui.components.posterColumns
import com.mangapill.app.ui.screens.reader.stripDecodeSize
import com.mangapill.app.ui.screens.reader.wideDecodeSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SizingTest {
    private fun count(cells: GridCells, available: Int) =
        with(cells) { Density(1f).calculateCrossAxisCellSizes(available, 14).size }

    @Test
    fun posterColumnsFollowTheWidthFromTabletsUp() {
        assertEquals(2, count(posterColumns(393), 361))
        assertEquals(3, count(posterColumns(600), 568))
        assertEquals(7, count(posterColumns(1280), 1144))
    }

    @Test
    fun noDecodedPageIsTooBigToDraw() {
        for (size in listOf(stripDecodeSize(1080, 2205), stripDecodeSize(2560, 2560), wideDecodeSize(2560))) {
            assertTrue("$size", size.first.toLong() * size.second * 4 < 100L * 1024 * 1024)
        }
        assertEquals(1680, stripDecodeSize(2560, 1680).first)
    }
}

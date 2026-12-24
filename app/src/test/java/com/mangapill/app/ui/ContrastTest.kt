package com.mangapill.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.mangapill.app.ui.theme.AppTheme
import com.mangapill.app.ui.theme.palette
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text colours stay readable (WCAG 4.5:1) on every surface they are drawn on, in every theme. */
class ContrastTest {
    private fun ratio(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun textIsReadableOnEverySurface() {
        AppTheme.entries.forEach { theme ->
            val p = theme.palette()
            listOf("primary" to p.textPrimary, "secondary" to p.textSecondary, "muted" to p.textMuted).forEach { (name, text) ->
                listOf("background" to p.background, "surface" to p.surface, "card" to p.card).forEach { (on, fill) ->
                    val r = ratio(text, fill)
                    assertTrue("$theme $name on $on is $r:1", r >= 4.5f)
                }
            }
        }
    }
}

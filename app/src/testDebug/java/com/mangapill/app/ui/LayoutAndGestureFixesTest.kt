package com.mangapill.app.ui

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.mangapill.app.data.model.Manga
import com.mangapill.app.ui.navigation.AdaptiveAppScaffold
import com.mangapill.app.ui.screens.home.HeroCarousel
import com.mangapill.app.ui.screens.reader.ZoomState
import com.mangapill.app.ui.screens.reader.zoomable
import com.mangapill.app.ui.screens.settings.AccountDialogFrame
import com.mangapill.app.ui.theme.MangapillTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp")
class LayoutAndGestureFixesTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun crossingTabletWidthKeepsScreenState() {
        var width by mutableStateOf(400)
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                MangapillTheme {
                    AdaptiveAppScaffold(rememberNavController()) {
                        var count by remember { mutableIntStateOf(0) }
                        Text("count $count", Modifier.clickable { count++ })
                    }
                }
            }
        }
        compose.onNodeWithText("count 0").performClick()

        width = 700

        compose.onNodeWithText("count 1").assertIsDisplayed()
    }

    @Test
    fun quickEdgeTapsEachCountAndTheMiddleStillDoubleTapZooms() {
        val zoom = ZoomState()
        var taps = 0
        compose.setContent {
            Box(
                Modifier.fillMaxSize().testTag("page").zoomable(
                    zoom,
                    onTap = { _, _ -> taps++ },
                    actsAtOnce = { at, size -> !zoom.isZoomed && at.x < size.width / 3f }
                )
            )
        }

        compose.onNodeWithTag("page").performTouchInput {
            val edge = Offset(10f, centerY)
            down(edge)
            up()
            advanceEventTime(80)
            down(edge)
            up()
        }
        compose.runOnIdle {
            assertEquals(2, taps)
            assertFalse(zoom.isZoomed)
        }

        compose.onNodeWithTag("page").performTouchInput {
            advanceEventTime(1000)
            down(center)
            up()
            advanceEventTime(80)
            down(center)
            up()
        }
        compose.runOnIdle {
            assertEquals(2, taps)
            assertTrue(zoom.isZoomed)
        }
    }

    @Test
    fun theSignInDialogScrollsToItsLastLine() {
        compose.setContent {
            MangapillTheme {
                AccountDialogFrame("Sign In", onClose = {}) {
                    repeat(30) { Text("line $it", Modifier.height(40.dp)) }
                }
            }
        }

        compose.onNodeWithText("line 29").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sign In").assertIsDisplayed()
    }

    @Test
    fun theCarouselKeepsTurningAfterATouchInterruptsATurn() {
        val items = (1..3).map { Manga(id = "$it", title = "Title $it", slug = "t$it", coverImage = "", sourceId = "mangapill") }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MangapillTheme {
                HeroCarousel(items, isSaved = { false }, onRead = {}, onInfo = {}, onToggleSave = {})
            }
        }
        fun shown() = (1..3).single { rank ->
            compose.onNodeWithText("#$rank Popular").let { node ->
                runCatching { node.assertIsDisplayed() }.isSuccess
            }
        }

        compose.mainClock.advanceTimeBy(6_200)
        compose.onRoot().performTouchInput {
            down(Offset(centerX, 100f))
            moveBy(Offset(-40f, 0f))
            up()
        }
        compose.mainClock.advanceTimeBy(4_000)
        val before = shown()
        compose.mainClock.advanceTimeBy(7_000)

        assertNotEquals(before, shown())
    }
}

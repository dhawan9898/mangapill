package com.mangapill.app.ui

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mangapill.app.ui.components.StateMessage
import com.mangapill.app.ui.theme.MangapillTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shared error state: the pattern for screen tests that run without an emulator. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StateMessageTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tryAgainRetries() {
        var retries = 0
        compose.setContent {
            MangapillTheme {
                StateMessage(Icons.Default.Warning, "Couldn't load", "Check your connection.", actionLabel = "Try again", onAction = { retries++ })
            }
        }

        compose.onNodeWithText("Couldn't load").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()

        assertEquals(1, retries)
    }
}

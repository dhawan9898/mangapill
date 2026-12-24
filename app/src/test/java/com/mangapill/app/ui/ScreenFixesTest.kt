package com.mangapill.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.mangapill.app.ui.components.GenreOnboardingSheet
import com.mangapill.app.ui.screens.home.SuggestionsPanel
import com.mangapill.app.ui.theme.MangapillTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A small phone with large text, where the layout bugs showed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h480dp", fontScale = 1.3f)
class ScreenFixesTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun firstRunButtonsStayOnScreen() {
        rule.setContent { MangapillTheme { GenreOnboardingSheet { } } }
        rule.onNodeWithText("Skip").assertIsDisplayed()
        rule.onNodeWithText("Pick a genre").assertIsDisplayed()
    }

    @Test
    fun oneLetterAsksForMoreInsteadOfSayingNoMatches() {
        rule.setContent {
            MangapillTheme { SuggestionsPanel("z", emptyList(), false, false, false, emptyList(), {}, {}, {}, {}) }
        }
        rule.onNodeWithText("Type at least 2 letters to search").assertIsDisplayed()
        rule.onNodeWithText("No matches", substring = true).assertDoesNotExist()
    }

    @Test fun aFailedSearchDoesNotClaimThereAreNoMatches() {
        rule.setContent {
            MangapillTheme { SuggestionsPanel("lantern", emptyList(), false, true, true, emptyList(), {}, {}, {}, {}) }
        }
        rule.onNodeWithText("Couldn't search. Check your connection and try again.").assertExists()
    }
}

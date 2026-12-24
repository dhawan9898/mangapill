package com.mangapill.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mangapill.app.data.download.DownloadState
import com.mangapill.app.data.download.DownloadedChapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.ui.components.manga.IntroCard
import com.mangapill.app.ui.screens.details.MoveCloseButton
import com.mangapill.app.ui.screens.details.MoveResults
import com.mangapill.app.ui.screens.library.ChapterLine
import com.mangapill.app.ui.theme.MangapillTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StateFixesTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun quickLookSaysTheChaptersFailedAndRetries() {
        var retries = 0
        val manga = Manga(id = "1", title = "Title", slug = "t", coverImage = "", sourceId = "mangapill")
        compose.setContent {
            MangapillTheme {
                IntroCard(
                    manga, chapters = null, progress = null, isBookmarked = false,
                    onBookmarkToggle = {}, onOpenDetails = {}, onChapter = {},
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    chaptersFailed = true, onRetry = { retries++ }
                )
            }
        }

        compose.onNodeWithText("Try again").performScrollTo().performClick()

        assertEquals(1, retries)
        compose.onNodeWithText("No chapters found on this source.").assertDoesNotExist()
    }

    @Test
    fun removingAFinishedDownloadAsksFirst() {
        var removed = 0
        compose.setContent {
            MangapillTheme {
                ChapterLine(DownloadedChapter("key", null, DownloadState.Done, 1024L), onClick = {}, onRemove = { removed++ })
            }
        }

        compose.onNodeWithContentDescription("Remove Saved chapter").performClick()
        assertEquals(0, removed)
        compose.onNodeWithText("Remove").performClick()

        assertEquals(1, removed)
    }

    @Test
    fun offlineSearchForAnotherSourceSaysSoAndRetries() {
        var retries = 0
        compose.setContent {
            MangapillTheme {
                Box { MoveResults(emptyList(), offline = true, onRetry = { retries++ }, onPick = {}) }
            }
        }

        compose.onNodeWithText("Couldn't search").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()

        assertEquals(1, retries)
    }

    @Test
    fun theMovePanelCannotBeClosedWhileMoving() {
        compose.setContent { MangapillTheme { MoveCloseButton(moving = true, onClose = {}) } }

        compose.onNodeWithContentDescription("Close").assertIsNotEnabled()
    }
}

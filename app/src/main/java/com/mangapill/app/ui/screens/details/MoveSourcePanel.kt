package com.mangapill.app.ui.screens.details

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import com.mangapill.app.data.ErrorText
import com.mangapill.app.data.download.DownloadSettings
import com.mangapill.app.ui.components.StateMessage
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.repository.MoveCandidate
import com.mangapill.app.data.repository.chaptersOf
import com.mangapill.app.data.repository.findMoveCandidates
import com.mangapill.app.data.repository.moveSeries
import com.mangapill.app.ui.components.ConfirmDialog
import com.mangapill.app.ui.components.MangaCover
import com.mangapill.app.ui.components.friendlyError
import com.mangapill.app.ui.theme.OledBackground
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A picked candidate and the chapters it lists, waiting for the go-ahead. */
private data class Picked(val candidate: MoveCandidate, val chapters: List<Chapter>)

/** Finds this series on the other sources and moves it, reading progress and all, to the one picked. */
// Whatever a source throws is shown to the reader, never crashes the page.
@Suppress("TooGenericExceptionCaught")
@Composable
internal fun MoveSourcePanel(manga: Manga, repository: MangaRepository, onClose: () -> Unit, onMoved: (Manga) -> Unit) {
    var query by rememberSaveable { mutableStateOf(manga.title) }
    var asked by rememberSaveable { mutableStateOf(manga.title) }
    var results by remember { mutableStateOf<List<MoveCandidate>?>(null) }
    var busy by remember { mutableStateOf(false) }
    // The move itself: leaving in the middle would keep the old page up after the series has gone.
    var moving by remember { mutableStateOf(false) }
    var offline by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<Picked?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler { if (!moving) onClose() }

    LaunchedEffect(asked, attempt) {
        results = null
        val found = repository.findMoveCandidates(manga, asked)
        // A source that fails counts as having nothing, so without a connection "nothing" means nothing.
        offline = found.isEmpty() && !DownloadSettings.get(context).isOnline()
        results = found
    }

    fun pick(candidate: MoveCandidate) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                val chapters = repository.chaptersOf(candidate.manga)
                if (chapters.isEmpty()) message = "${candidate.sourceName} lists no chapters for that title."
                else picked = Picked(candidate, chapters)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = friendlyError(e)
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(OledBackground)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp)
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Move to another source", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            MoveCloseButton(moving, onClose)
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Title to look for") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) asked = query }),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = PurpleAccent, unfocusedBorderColor = TextMuted.copy(alpha = 0.35f),
                focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary, cursorColor = PurpleAccent
            )
        )
        message?.let { Text(it, color = PurpleAccent, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
        val found = results
        Box(Modifier.fillMaxSize()) {
            MoveResults(found, offline, onRetry = { attempt++ }, onPick = ::pick)
            if (busy) CircularProgressIndicator(color = PurpleAccent, modifier = Modifier.align(Alignment.Center))
        }
    }

    picked?.let { choice ->
        val numbers = choice.chapters.map { it.chapterNumber }
        ConfirmDialog(
            title = "Move to ${choice.candidate.sourceName}?",
            message = "\"${choice.candidate.manga.title}\" has ${choice.chapters.size} chapters there, up to chapter " +
                "${formatChapterNumber(numbers.maxOrNull() ?: 0f)}. Your reading progress and My List entry move with it, " +
                "matched by chapter number. Downloaded chapters and read ticks also stay under the old source.",
            confirmLabel = "Move",
            danger = false,
            onConfirm = {
                picked = null
                busy = true
                moving = true
                scope.launch {
                    val moved = repository.moveSeries(manga, choice.candidate.manga, choice.chapters)
                    busy = false
                    moving = false
                    if (moved) onMoved(choice.candidate.manga) else message = "Could not move it. Nothing was changed."
                }
            },
            onDismiss = { picked = null }
        )
    }
}

@Composable
internal fun MoveCloseButton(moving: Boolean, onClose: () -> Unit) {
    IconButton(onClick = onClose, enabled = !moving) {
        Icon(Icons.Default.Close, contentDescription = "Close", tint = if (moving) TextMuted else TextPrimary)
    }
}

/** What the other sources have: still looking (null), nothing, no connection, or the titles to pick from. */
@Composable
internal fun BoxScope.MoveResults(found: List<MoveCandidate>?, offline: Boolean, onRetry: () -> Unit, onPick: (MoveCandidate) -> Unit) {
    when {
        found == null -> CircularProgressIndicator(color = PurpleAccent, modifier = Modifier.align(Alignment.Center))
        found.isEmpty() && offline -> StateMessage(
            icon = Icons.Default.CloudOff,
            title = "Couldn't search",
            message = ErrorText.OFFLINE,
            actionLabel = "Try again",
            onAction = onRetry
        )
        found.isEmpty() -> Text(
            "No other source has it under that name. Try another spelling.",
            color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 24.dp)
        )
        else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
            items(found, key = { it.manga.key }) { candidate ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(candidate) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MangaCover(candidate.manga, Modifier.width(48.dp).height(68.dp).clip(RoundedCornerShape(8.dp)))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(candidate.manga.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            candidate.sourceName + if (candidate.match == SAME_NAME) " · same name" else "",
                            color = TextSecondary, fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

private const val SAME_NAME = 100

package com.mangapill.app.ui.screens.library

import com.mangapill.app.ui.components.posterColumns
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.model.BookmarkStatus
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.repository.LibraryEntry
import com.mangapill.app.data.repository.HistoryEntry
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.components.ConfirmDialog
import com.mangapill.app.ui.components.MangaCover
import com.mangapill.app.ui.components.MangaPosterCard
import com.mangapill.app.ui.components.ScreenHeader
import com.mangapill.app.ui.components.SegmentedControl
import com.mangapill.app.ui.components.StateMessage
import com.mangapill.app.ui.components.glass.liquidGlass
import com.mangapill.app.ui.components.readableWidth
import com.mangapill.app.ui.navigation.bottomContentPadding
import com.mangapill.app.ui.screens.details.formatChapterNumber
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/**
 * "My Library", laid out like AniStream's: a History | My List | Downloads switch under the title,
 * the reading history (resume, remove one, clear all), the saved titles (search, sort, remove) and
 * the downloaded chapters. Removing from either list can be undone for a few seconds.
 */
@Composable
fun LibraryScreen(
    repository: MangaRepository,
    onMangaSelect: (Manga) -> Unit,
    onContinue: (HistoryEntry) -> Unit,
    // Empty lists offer a way to fill them: Home.
    onBrowse: () -> Unit = {},
    onReadChapter: (Manga, com.mangapill.app.data.model.Chapter) -> Unit = { m, _ -> onMangaSelect(m) },
    // The new-chapter notification was tapped.
    showUpdates: Boolean = false,
    onUpdatesShown: () -> Unit = {}
) {
    val allHistory by remember { repository.historyEntries() }.collectAsState(initial = null)
    // Null until read: an empty list is only called empty once it is known to be.
    val allSaved by remember { repository.library() }.collectAsState(initial = null)
    val updates by remember { repository.newChapterUpdates() }.collectAsState(initial = null)
    val undo = remember { PendingRemovals() }
    DisposableEffect(undo) { onDispose { undo.commit() } }
    // A removed row is hidden at once, and really removed when the chance to undo has passed.
    val history = allHistory?.filter { "h:" + it.manga.key != undo.current?.id }
    val library = allSaved?.filter { "l:" + it.manga.key != undo.current?.id }
    var tab by rememberSaveable { mutableStateOf(TAB_HISTORY) }
    LaunchedEffect(showUpdates) {
        if (showUpdates) {
            tab = TAB_UPDATES
            onUpdatesShown()
        }
    }
    var confirmClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Comic files of the reader's own: picked here, listed under "On device".
    val local = repository.local
    val importing = local?.status?.collectAsState()?.value
    val importFiles = rememberFileImport(local) { tab = TAB_DEVICE }

    // Back on another list returns to History first, then leaves the tab.
    BackHandler(enabled = tab != 0) { tab = 0 }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding().readableWidth()) {
        ScreenHeader("My Library") {
            if (local != null) ImportButton(importFiles)
            if (tab == TAB_HISTORY && !history.isNullOrEmpty()) {
                IconButton(onClick = { confirmClear = true }) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear history", tint = TextSecondary)
                }
            }
        }
        // Four lists: only Updates carries a count, so that every name fits on a small phone.
        SegmentedControl(
            options = listOf("History", "My List", "Updates", "On device"),
            selectedIndex = tab,
            onSelect = { tab = it },
            counts = listOf(null, null, updates?.size ?: 0, null),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
        )
        if (local != null && importing != null) {
            ImportBanner(importing, local::cancel, local::dismiss, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp))
        }
        AnimatedContent(
            targetState = tab,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
            label = "libraryTab",
            modifier = Modifier.fillMaxSize()
        ) { selected ->
            when (selected) {
                TAB_HISTORY -> if (history != null) HistoryList(history, onContinue, onRemove = { entry ->
                    undo.remove("h:" + entry.manga.key, "Removed ${entry.manga.title} from history") {
                        repository.removeFromHistory(entry.manga)
                    }
                }, onBrowse = onBrowse)
                TAB_MY_LIST -> if (library != null) SavedGrid(library, onMangaSelect, onRemove = { manga ->
                    undo.remove("l:" + manga.key, "Removed ${manga.title} from My List") {
                        // Only removes: pressing twice must never add it back.
                        if (repository.isBookmarked(manga.sourceId, manga.id).first()) repository.toggleBookmark(manga)
                    }
                }, onMove = { manga, status -> scope.launch { repository.setBookmarkStatus(manga, status) } }, onBrowse = onBrowse)
                TAB_UPDATES -> updates?.let { UpdatesTab(repository, it, onMangaSelect) }
                else -> DownloadsTab(repository, onMangaSelect, onReadChapter, onBrowse, importFiles)
            }
        }
    }
    UndoBar(undo, Modifier.align(Alignment.BottomCenter))
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Clear reading history?",
            message = "Your progress for all ${history.orEmpty().size} titles will be forgotten. Saved titles stay in My List.",
            confirmLabel = "Clear",
            onConfirm = {
                confirmClear = false
                undo.commit()
                scope.launch { repository.clearHistory() }
            },
            onDismiss = { confirmClear = false }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryList(entries: List<HistoryEntry>, onContinue: (HistoryEntry) -> Unit, onRemove: (HistoryEntry) -> Unit, onBrowse: () -> Unit) {
    if (entries.isEmpty()) {
        StateMessage(
            icon = Icons.Default.History,
            title = "Nothing read yet",
            message = "Chapters you open will appear here so you can pick up where you left off. Have your own comic files? Use Import files.",
            actionLabel = "Find something to read",
            onAction = onBrowse,
            actionIcon = null
        )
        return
    }
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomContentPadding()),
        modifier = Modifier.fillMaxSize()
    ) {
        items(entries, key = { it.manga.key }) { entry ->
            Row(
                modifier = Modifier
                    .animateItem(fadeInSpec = null, fadeOutSpec = null)
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(18.dp), 0.06f)
                    .clickable { onContinue(entry) }
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.width(56.dp).height(82.dp).clip(RoundedCornerShape(10.dp))) {
                    MangaCover(entry.manga, Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        entry.manga.title,
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "Chapter ${formatChapterNumber(entry.chapterNumber)} · page ${entry.lastReadPage}",
                        color = PurpleAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    LinearProgressIndicator(
                        progress = { (entry.progress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                        color = PurpleAccent,
                        trackColor = PurpleAccent.copy(alpha = 0.25f)
                    )
                    Text(
                        DateUtils.getRelativeTimeSpanString(entry.lastReadAt).toString(),
                        color = TextMuted,
                        fontSize = 11.sp
                    )
                }
                IconButton(onClick = { onRemove(entry) }) {
                    Icon(Icons.Default.Close, contentDescription = "Remove ${entry.manga.title} from history", tint = TextMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

private const val TAB_HISTORY = 0
private const val TAB_MY_LIST = 1
private const val TAB_UPDATES = 2
private const val TAB_DEVICE = 3

private enum class SavedSort(val label: String) { RECENT("Recently added"), TITLE("Title A to Z") }

@Composable
private fun SavedGrid(
    library: List<LibraryEntry>,
    onMangaSelect: (Manga) -> Unit,
    onRemove: (Manga) -> Unit,
    onMove: (Manga, BookmarkStatus) -> Unit,
    onBrowse: () -> Unit
) {
    if (library.isEmpty()) {
        StateMessage(
            icon = Icons.Default.BookmarkBorder,
            title = "Your list is empty",
            message = "Tap the bookmark on any title to keep it here. Your own comic files are under On device.",
            actionLabel = "Browse manga",
            onAction = onBrowse,
            actionIcon = null
        )
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(SavedSort.RECENT) }
    var category by rememberSaveable { mutableStateOf<BookmarkStatus?>(null) }
    var menuFor by remember { mutableStateOf<LibraryEntry?>(null) }
    val shown = remember(library, query, sort, category) {
        val matching = library.filter {
            (category == null || it.status == category) && (query.isBlank() || it.manga.title.contains(query.trim(), ignoreCase = true))
        }.map { it.manga }
        if (sort == SavedSort.TITLE) matching.sortedBy { it.title.lowercase() } else matching
    }
    LazyVerticalGrid(
        columns = posterColumns(LocalConfiguration.current.screenWidthDp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomContentPadding()),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search My List", color = TextMuted) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search", tint = TextMuted)
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
                CategoryChips(library, category) { category = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { sort = SavedSort.entries[(sort.ordinal + 1) % SavedSort.entries.size] }) {
                        Icon(Icons.Default.SwapVert, contentDescription = "Change order", tint = PurpleAccent, modifier = Modifier.size(16.dp))
                        Text(" " + sort.label, color = TextSecondary, fontSize = 12.sp)
                    }
                    Text("Hold a cover to move or remove it", color = TextMuted, fontSize = 11.sp)
                }
                if (shown.isEmpty()) {
                    Text(
                        if (query.isBlank()) "Nothing is marked ${category?.label} yet." else "No saved title matches \"${query.trim()}\"",
                        color = TextSecondary, fontSize = 13.sp
                    )
                }
            }
        }
        items(shown, key = { it.key }) { manga ->
            MangaPosterCard(manga = manga, onClick = { onMangaSelect(manga) }, onLongClick = { menuFor = library.firstOrNull { it.manga.key == manga.key } })
        }
    }

    menuFor?.let { entry ->
        CategoryDialog(
            entry = entry,
            onMove = {
                menuFor = null
                onMove(entry.manga, it)
            },
            onRemove = {
                menuFor = null
                onRemove(entry.manga)
            },
            onDismiss = { menuFor = null }
        )
    }
}

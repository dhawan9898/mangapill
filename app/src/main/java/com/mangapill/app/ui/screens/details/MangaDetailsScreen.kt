package com.mangapill.app.ui.screens.details

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.mangapill.app.ui.screens.library.DELETE_FAILED
import com.mangapill.app.ui.components.READABLE_WIDTH
import com.mangapill.app.data.repository.setRead
import com.mangapill.app.data.scraper.LocalScraper
import com.mangapill.app.data.scraper.SourceRegistry
import com.mangapill.app.ui.components.ConfirmDialog
import com.mangapill.app.ui.screens.library.DeleteTitleDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.download.DownloadState
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.MangaStatus
import com.mangapill.app.data.repository.LibraryEntry
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.screens.library.CategoryDialog
import com.mangapill.app.ui.components.MangaCover
import com.mangapill.app.ui.components.DownloadAllButton
import com.mangapill.app.ui.components.KeepPosition
import com.mangapill.app.ui.components.rememberNotificationAsk
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import com.mangapill.app.ui.components.glass.GlassIconButton
import com.mangapill.app.ui.components.glass.PrimaryButton
import com.mangapill.app.ui.components.glass.liquidGlass
import com.mangapill.app.ui.components.manga.StatusTag
import com.mangapill.app.ui.components.RatingBadge
import com.mangapill.app.ui.components.StateMessage
import com.mangapill.app.ui.components.friendlyError
import com.mangapill.app.ui.components.shimmer
import com.mangapill.app.ui.theme.BlueStatus
import com.mangapill.app.ui.theme.EmeraldStatus
import com.mangapill.app.ui.theme.OledBackground
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import com.mangapill.app.data.repository.ResumeKind
import com.mangapill.app.data.repository.ResumeTarget
import com.mangapill.app.data.repository.resumeTarget
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.compose.material.icons.outlined.LiveTv

@OptIn(ExperimentalLayoutApi::class)
// Whatever a source throws while loading is shown to the reader, never crashes the page.
@Suppress("TooGenericExceptionCaught")
@Composable
fun MangaDetailsScreen(
    sourceId: String,
    mangaId: String,
    repository: MangaRepository,
    onBack: () -> Unit,
    onChapterSelect: (Chapter) -> Unit,
    /** The series was moved to another source; its new entry takes this page's place. */
    onMoved: (Manga) -> Unit = {}
) {
    val scope = rememberCoroutineScope()

    var manga by remember { mutableStateOf<Manga?>(null) }
    // Coming back from the reader shows the list it was opened from at once, at the same position.
    var chapters by remember { mutableStateOf(repository.recentChapterList(sourceId, mangaId)) }
    var loading by remember { mutableStateOf(true) }
    var chaptersLoading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var chaptersError by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }

    var chapterFilter by rememberSaveable { mutableStateOf("") }
    val seriesKey = "$sourceId:$mangaId"
    var newestFirst by remember(seriesKey) { mutableStateOf(!repository.prefs.isOldestFirst(seriesKey)) }
    var synopsisExpanded by rememberSaveable { mutableStateOf(false) }

    // Null until read from the database, so the button never offers chapter 1 for a moment first.
    val progress by remember(sourceId, mangaId) { repository.seriesProgress(sourceId, mangaId) }.collectAsState(initial = null)
    val bookmarked by remember(sourceId, mangaId) { repository.isBookmarked(sourceId, mangaId) }.collectAsState(initial = false)

    val category by remember(sourceId, mangaId) { repository.bookmarkStatus(sourceId, mangaId) }.collectAsState(initial = null)
    var choosingCategory by remember { mutableStateOf(false) }

    // Offline downloads: state per chapter, and the chapter whose removal is being confirmed.
    val downloads = repository.downloads
    val downloadStates by remember(downloads) { downloads?.states ?: MutableStateFlow<Map<String, DownloadState>>(emptyMap()) }.collectAsState()
    var removing by remember { mutableStateOf<Chapter?>(null) }
    var moving by rememberSaveable { mutableStateOf(false) }
    // An imported title: nothing to download or move, and its books can be deleted.
    val imported = sourceId == LocalScraper.ID
    var deletingBook by remember { mutableStateOf<Chapter?>(null) }
    var deletingTitle by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    /** Marks by hand; says so when it could not be saved. */
    fun mark(targets: List<Chapter>, read: Boolean) {
        scope.launch {
            if (!repository.setRead(sourceId, mangaId, chapters, targets, read)) {
                android.widget.Toast.makeText(context, "Could not save that", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Debounce chapter clicks to prevent rapid double taps opening multiple reader instances
    var lastChapterClickTime by remember { mutableStateOf(0L) }
    val safeChapterSelect: (Chapter) -> Unit = remember(onChapterSelect) {
        { chapter ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastChapterClickTime >= 800L) {
                lastChapterClickTime = now
                onChapterSelect(chapter)
            }
        }
    }

    LaunchedEffect(sourceId, mangaId, reloadTick) {
        loading = true
        error = null
        // The two load side by side and each shows as soon as it is there.
        launch {
            // What is saved on the phone first: a slow source must not keep the page empty.
            if (manga == null) manga = repository.savedManga(sourceId, mangaId)
            try {
                manga = repository.getMangaDetails(sourceId, mangaId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = friendlyError(e)
            }
            loading = false
        }
        launch {
            chaptersLoading = true
            chaptersError = null
            try {
                chapters = repository.getChapterList(sourceId, mangaId, force = reloadTick > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chaptersError = friendlyError(e)
            }
            chaptersLoading = false
        }
    }

    val visibleChapters = remember(chapters, chapterFilter, newestFirst) {
        val filtered = if (chapterFilter.isBlank()) chapters else chapters.filter {
            it.title?.contains(chapterFilter, ignoreCase = true) == true ||
                formatChapterNumber(it.chapterNumber).contains(chapterFilter.trim())
        }
        // Scrapers return newest first.
        if (newestFirst) filtered else filtered.reversed()
    }

    val readIds = remember(chapters, progress) { progress?.readIds(chapters).orEmpty() }
    val target = remember(chapters, progress) { progress?.let { resumeTarget(chapters, it) } }
    val listState = rememberLazyListState()
    KeepPosition(listState, ready = manga != null && chapters.isNotEmpty())
    // Once the cover has scrolled away, a bar with the title takes its place.
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }

    val shown = manga
    val current = category
    if (choosingCategory && shown != null && current != null) {
        CategoryDialog(
            entry = LibraryEntry(shown, current),
            onMove = {
                choosingCategory = false
                scope.launch { repository.setBookmarkStatus(shown, it) }
            },
            onRemove = {
                choosingCategory = false
                scope.launch { repository.toggleBookmark(shown) }
            },
            onDismiss = { choosingCategory = false }
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Tablets and landscape: the page keeps a readable width, and still scrolls from the margins.
        val side = ((maxWidth - READABLE_WIDTH) / 2).coerceAtLeast(0.dp)
        val m = manga
        when {
            loading && m == null -> DetailsSkeleton()

            m == null -> {
                StateMessage(
                    icon = Icons.Default.CloudOff,
                    title = "Couldn't load this title",
                    message = error ?: "Unknown error",
                    modifier = Modifier.align(Alignment.Center),
                    actionLabel = "Try again",
                    onAction = { reloadTick++ }
                )
            }

            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = side),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item { Hero(m) }

                item {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        val fontScale = LocalDensity.current.fontScale
                        val start: @Composable (Modifier) -> Unit = { modifier ->
                            PrimaryButton(
                                onClick = { target?.let { safeChapterSelect(it.chapter) } },
                                enabled = target != null,
                                modifier = modifier
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = when {
                                        target != null -> target.label
                                        chaptersLoading || progress == null -> "Loading…"
                                        else -> "No chapters"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        val actions: @Composable () -> Unit = {
                            GlassIconButton(
                                icon = if (bookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = if (bookmarked) "Remove from library" else "Add to library",
                                onClick = { scope.launch { repository.toggleBookmark(m) } },
                                active = bookmarked
                            )
                            // The anime of this title in AniStream (the sibling app), when installed.
                            val ctx = androidx.compose.ui.platform.LocalContext.current
                            GlassIconButton(
                                icon = Icons.Outlined.LiveTv,
                                contentDescription = "Watch the anime in AniStream",
                                onClick = { com.mangapill.app.CrossApp.watchAnime(ctx, m.title) }
                            )
                        }
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            // A narrow phone or large text: the main button gets a line of its own.
                            if (maxWidth / fontScale < 270.dp) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    start(Modifier.fillMaxWidth())
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { actions() }
                                }
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    start(Modifier.weight(1f))
                                    actions()
                                }
                            }
                        }
                        // Saved titles show which list they are in, and can be moved from here.
                        category?.let { current ->
                            Text(
                                text = "In My List: ${current.label} · Change",
                                color = TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { choosingCategory = true }
                                    .minimumInteractiveComponentSize()
                                    .padding(horizontal = 4.dp)
                            )
                        }
                        target?.other?.let { other ->
                            Text(
                                text = "Or go to Ch. ${formatChapterNumber(other.chapterNumber)}",
                                color = PurpleAccent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { safeChapterSelect(other) }
                                    .minimumInteractiveComponentSize()
                                    .padding(horizontal = 4.dp)
                            )
                        }

                        if (m.genres.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                m.genres.take(10).forEach { g ->
                                    Text(
                                        text = g,
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(com.mangapill.app.ui.theme.TrackOff)
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Source: ${SourceRegistry.name(sourceId)}  ·  " + if (imported) "Delete title" else "Move to another",
                            color = PurpleAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { if (imported) deletingTitle = true else moving = true }
                                .minimumInteractiveComponentSize()
                        )

                        if (m.synopsis.isNotBlank()) {
                            Column {
                                Text(
                                    text = m.synopsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                    maxLines = if (synopsisExpanded) Int.MAX_VALUE else 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (synopsisExpanded) "Show less" else "Read more",
                                    color = PurpleAccent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clickable { synopsisExpanded = !synopsisExpanded }
                                        .minimumInteractiveComponentSize()
                                )
                            }
                        }
                    }
                }

                item {
                    Column(Modifier.padding(horizontal = 16.dp).padding(top = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(if (chapters.isEmpty()) "Chapters" else "Chapters (${chapters.size})", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = TextPrimary)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Saves every chapter listed below (all of them, or the ones the filter shows).
                                if (downloads != null && !imported && visibleChapters.isNotEmpty()) {
                                    DownloadAllButton(
                                        repository, sourceId, mangaId, visibleChapters, chapters,
                                        filtered = chapterFilter.isNotBlank(), readIds = readIds, continueAt = target?.chapter
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            newestFirst = !newestFirst
                                            repository.prefs.setOldestFirst(seriesKey, !newestFirst)
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.SwapVert, contentDescription = null, tint = PurpleAccent, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (newestFirst) "Newest" else "Oldest", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (chapters.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = chapterFilter,
                                onValueChange = { chapterFilter = it },
                                placeholder = { Text("Jump to chapter…", color = TextMuted) },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = PurpleAccent,
                                    unfocusedBorderColor = TextMuted.copy(alpha = 0.35f),
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary,
                                    cursorColor = PurpleAccent
                                )
                            )
                        }
                    }
                }

                if (chapters.isEmpty()) {
                    item {
                        if (chaptersLoading) {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(56.dp).clip(RoundedCornerShape(12.dp)).shimmer())
                        } else {
                            StateMessage(
                                icon = Icons.Default.CloudOff,
                                title = if (chaptersError != null) "Couldn't load chapters" else "No chapters available",
                                message = chaptersError ?: "This title has no readable chapters yet.",
                                actionLabel = if (chaptersError != null) "Retry" else null,
                                onAction = { reloadTick++ }
                            )
                        }
                    }
                }

                // The list on screen is an earlier one: say so, or a new chapter seems not to exist.
                if (chapters.isNotEmpty() && chaptersError != null) {
                    item { RefreshFailedRow(onRetry = { reloadTick++ }) }
                }

                items(visibleChapters, key = { it.id }) { chapter ->
                    ChapterRow(
                        chapter = chapter,
                        isCurrent = target?.kind != ResumeKind.START && target?.chapter?.id == chapter.id,
                        isRead = chapter.id in readIds,
                        onClick = { safeChapterSelect(chapter) },
                        onMark = { read -> mark(listOf(chapter), read) },
                        // This one and every chapter before it in reading order (the list is newest first).
                        onMarkUpTo = { mark(chapters.drop(chapters.indexOf(chapter)), true) },
                        showDownload = downloads != null && !imported,
                        name = chapter.title.takeIf { imported },
                        onDelete = if (imported) ({ deletingBook = chapter }) else null,
                        download = downloads?.let { downloadStates[it.keyOf(sourceId, mangaId, chapter.id)] },
                        onDownload = { repository.downloadChapter(sourceId, mangaId, chapter, chapters) },
                        // A finished download is only removed after asking; one in progress just stops.
                        onRemove = { state ->
                            if (state is DownloadState.Done) removing = chapter
                            else downloads?.remove(sourceId, mangaId, chapter.id)
                        }
                    )
                }

                item { Spacer(Modifier.height(24.dp)) }
            }
        }

        if (moving && m != null) {
            MoveSourcePanel(
                manga = m,
                repository = repository,
                onClose = { moving = false },
                onMoved = {
                    moving = false
                    onMoved(it)
                }
            )
        }

        removing?.let { chapter ->
            AlertDialog(
                onDismissRequest = { removing = null },
                title = { Text("Remove download?") },
                text = { Text("Chapter ${formatChapterNumber(chapter.chapterNumber)} will no longer be available offline.") },
                confirmButton = {
                    TextButton(onClick = {
                        downloads?.remove(sourceId, mangaId, chapter.id)
                        removing = null
                    }) { Text("Remove") }
                },
                dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } }
            )
        }

        deletingBook?.let { book ->
            ConfirmDialog(
                title = "Delete this book?",
                message = "${book.title} and its reading progress are removed from this phone. The file you imported it from stays where it is.",
                confirmLabel = "Delete",
                onConfirm = {
                    deletingBook = null
                    scope.launch {
                        if (repository.local?.deleteBook(book.id) == false) return@launch toast(context, DELETE_FAILED)
                        // The last book takes the title with it.
                        if (chapters.size <= 1) onBack() else reloadTick++
                    }
                },
                onDismiss = { deletingBook = null }
            )
        }

        if (deletingTitle && m != null) {
            DeleteTitleDialog(
                m.title, chapters.size,
                onConfirm = {
                    deletingTitle = false
                    scope.launch {
                        if (repository.local?.deleteTitle(mangaId) == false) return@launch toast(context, DELETE_FAILED)
                        onBack()
                    }
                },
                onDismiss = { deletingTitle = false }
            )
        }

        AnimatedVisibility(visible = m != null && scrolled, enter = fadeIn(), exit = fadeOut()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(OledBackground)
                    .statusBarsPadding()
                    // The same height as the back button and its margins, which sit on top of the bar.
                    .heightIn(min = 64.dp)
                    .padding(start = 66.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = m?.title.orEmpty(),
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }
                )
            }
        }

        // Floating back button, above everything else (the move panel has its own way out).
        if (!moving) GlassIconButton(
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            onClick = onBack,
            modifier = Modifier.statusBarsPadding().padding(10.dp)
        )
    }
}

@Composable
internal fun RefreshFailedRow(onRetry: () -> Unit) {
    Text(
        text = "Couldn't refresh · Retry",
        color = PurpleAccent,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onRetry)
            .minimumInteractiveComponentSize()
    )
}

@Composable
private fun Hero(manga: Manga) {
    // Taller when large text needs it.
    Box(Modifier.fillMaxWidth().heightIn(min = 340.dp), contentAlignment = Alignment.BottomStart) {
        // Blurred backdrop that dissolves into the aurora background instead of ending in a hard edge.
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.verticalGradient(listOf(Color.Black, Color.Black.copy(alpha = 0.6f), Color.Transparent)),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            MangaCover(manga, Modifier.fillMaxSize().blur(22.dp), alpha = 0.55f)
            // Darkens the blurred cover on the dark themes, washes it out on the light one, so the
            // title under it always reads.
            val light = com.mangapill.app.ui.theme.LocalPalette.current.isLight
            Box(Modifier.fillMaxSize().background(if (light) Color.White.copy(alpha = 0.45f) else Color.Black.copy(alpha = 0.35f)))
        }
        Row(
            modifier = Modifier.statusBarsPadding().padding(horizontal = 16.dp).padding(top = 64.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Box(
                Modifier
                    .width(124.dp)
                    .height(186.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(14.dp))
            ) {
                MangaCover(manga, Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f).padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = manga.title,
                    color = TextPrimary,
                    fontSize = 22.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusTag(manga.status)
                    RatingBadge(manga.rating)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChapterRow(
    chapter: Chapter,
    isCurrent: Boolean,
    isRead: Boolean,
    onClick: () -> Unit,
    onMark: (Boolean) -> Unit,
    onMarkUpTo: () -> Unit,
    showDownload: Boolean = false,
    /** Shown instead of the chapter number (an imported book: "Volume 2"). */
    name: String? = null,
    onDelete: (() -> Unit)? = null,
    download: DownloadState? = null,
    onDownload: () -> Unit = {},
    onRemove: (DownloadState) -> Unit = {}
) {
    val shape = RoundedCornerShape(12.dp)
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .liquidGlass(shape, if (isRead) 0.02f else 0.06f)
            .then(if (isCurrent) Modifier.border(1.5.dp, PurpleAccent, shape) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = { menu = true }, onLongClickLabel = "Mark read or unread")
            .padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = name ?: if (chapter.chapterNumber > 0f || chapter.title == null) "Chapter ${formatChapterNumber(chapter.chapterNumber)}"
                else chapter.title.orEmpty(),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (isRead) TextMuted else TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = chapter.title?.takeIf { name == null && chapter.chapterNumber > 0f && !it.startsWith("Chapter", ignoreCase = true) }
            if (subtitle != null) {
                Text(subtitle, fontSize = 12.sp, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (isRead) {
            Icon(Icons.Default.CheckCircle, contentDescription = "Read", tint = EmeraldStatus, modifier = Modifier.size(16.dp))
        } else {
            chapter.releaseDate?.let { Text(it, fontSize = 11.sp, color = TextMuted) }
        }
        if (showDownload) {
            Spacer(Modifier.width(6.dp))
            DownloadControl(download, onDownload, onRemove)
        }
        Box {
            Box(
                Modifier.clip(RoundedCornerShape(10.dp)).clickable { menu = true }.minimumInteractiveComponentSize(),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = "Chapter options", tint = TextSecondary, modifier = Modifier.size(20.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(if (isRead) "Mark as unread" else "Mark as read") },
                    onClick = {
                        menu = false
                        onMark(!isRead)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Mark read up to here") },
                    onClick = {
                        menu = false
                        onMarkUpTo()
                    }
                )
                if (onDelete != null) {
                    DropdownMenuItem(
                        text = { Text("Delete this book") },
                        onClick = {
                            menu = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

/** Download / progress (tap to stop) / downloaded (tap to remove) / failed (tap to try again). */
@Composable
private fun DownloadControl(state: DownloadState?, onDownload: () -> Unit, onRemove: (DownloadState) -> Unit) {
    val askNotifications = rememberNotificationAsk()
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { if (state == null || state is DownloadState.Failed) { askNotifications(); onDownload() } else onRemove(state) }
            .minimumInteractiveComponentSize()
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (state) {
            null -> Icon(Icons.Default.Download, contentDescription = "Download chapter", tint = TextSecondary, modifier = Modifier.size(20.dp))
            is DownloadState.Queued -> Icon(Icons.Default.Schedule, contentDescription = "Waiting to download. Tap to cancel", tint = TextSecondary, modifier = Modifier.size(20.dp))
            is DownloadState.Running -> {
                if (state.total > 0) {
                    Text("${state.done}/${state.total}", fontSize = 11.sp, color = TextSecondary)
                    Spacer(Modifier.width(6.dp))
                }
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = PurpleAccent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    Icon(Icons.Default.Close, contentDescription = "Stop download", tint = TextSecondary, modifier = Modifier.size(10.dp))
                }
            }
            is DownloadState.Done -> Icon(Icons.Default.DownloadDone, contentDescription = "Downloaded. Tap to remove", tint = EmeraldStatus, modifier = Modifier.size(20.dp))
            is DownloadState.Failed -> Icon(Icons.Default.ErrorOutline, contentDescription = "Download failed. Tap to try again", tint = Color(0xFFE5484D), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun DetailsSkeleton() {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp).padding(top = 48.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.width(124.dp).height(186.dp).clip(RoundedCornerShape(14.dp)).shimmer())
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.width(180.dp).height(24.dp).clip(RoundedCornerShape(6.dp)).shimmer())
                Box(Modifier.width(120.dp).height(16.dp).clip(RoundedCornerShape(6.dp)).shimmer())
            }
        }
        repeat(5) { Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(12.dp)).shimmer()) }
    }
}

/** What the main button says: always the chapter it opens. */
val ResumeTarget.label: String
    get() {
        val number = "Ch. ${formatChapterNumber(chapter.chapterNumber)}"
        return when (kind) {
            ResumeKind.START -> "Start reading"
            ResumeKind.RESUME -> "Resume $number"
            ResumeKind.NEXT -> "Continue with $number"
            ResumeKind.CAUGHT_UP -> "Caught up · $number"
        }
    }

fun formatChapterNumber(n: Float): String =
    if (n % 1f == 0f) n.toInt().toString() else n.toString()

private fun toast(context: android.content.Context, text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()

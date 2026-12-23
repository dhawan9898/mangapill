package com.mangapill.app.ui.screens.reader

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.material.icons.filled.SwapHoriz
import kotlinx.coroutines.launch

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import android.content.Context
import coil.imageLoader
import coil.request.ImageRequest
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.repository.chapterAfter
import com.mangapill.app.data.repository.chapterBefore
import com.mangapill.app.ui.components.StateMessage
import com.mangapill.app.ui.components.friendlyError
import com.mangapill.app.ui.components.shimmer
import com.mangapill.app.ui.screens.details.formatChapterNumber
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import kotlinx.coroutines.flow.distinctUntilChanged

/** The reader keeps its black page and light controls whatever the app theme is. */
@Composable
fun DualModeReaderScreen(
    sourceId: String,
    mangaId: String,
    chapterId: String,
    chapterNumber: Float,
    repository: MangaRepository,
    onBack: () -> Unit,
    onOpenChapter: (Chapter) -> Unit
) {
    com.mangapill.app.ui.theme.AlwaysDark {
        ReaderContent(sourceId, mangaId, chapterId, chapterNumber, repository, onBack, onOpenChapter)
    }
}

@OptIn(ExperimentalFoundationApi::class)
// A chapter list that does not load is shown as such at the end of the chapter (chaptersState).
@Suppress("SwallowedException")
@Composable
private fun ReaderContent(
    sourceId: String,
    mangaId: String,
    chapterId: String,
    chapterNumber: Float,
    repository: MangaRepository,
    onBack: () -> Unit,
    onOpenChapter: (Chapter) -> Unit
) {
    var pages by remember { mutableStateOf<List<PageImage>>(emptyList()) }
    var chapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var chaptersState by remember { mutableStateOf(ChapterListState.LOADING) }
    var chaptersTick by remember { mutableIntStateOf(0) }
    var startPage by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    /** Set when another source served the pages (the title's own source has none). */
    var servedBy by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    // The mode is remembered across chapters and app restarts.
    val defaultMode by repository.prefs.readerMode.collectAsState()
    val seriesModes by repository.prefs.seriesReaderModes.collectAsState()
    val seriesKey = "$sourceId:$mangaId"
    // A series keeps the mode chosen for it (a webtoon stays vertical, a manga right to left).
    val readerMode = seriesModes[seriesKey] ?: defaultMode
    val keepScreenOn by repository.prefs.keepScreenOn.collectAsState()
    val tapToTurn by repository.prefs.tapToTurn.collectAsState()
    val paged = readerMode != ReaderMode.WEBTOON
    val rtl = readerMode == ReaderMode.MANGA_RTL
    // Set by the pager branch: turns one page forward (+1) or back (-1) in reading order.
    var turnPage by remember { mutableStateOf<(Int) -> Unit>({}) }
    var showControls by remember { mutableStateOf(true) }
    var currentPage by remember { mutableIntStateOf(1) }
    val zoom = rememberZoomState()
    // Set by the active reader branch: scrolls the list / pager by whatever a zoomed pan couldn't use.
    var overflowHandler by remember { mutableStateOf<(Offset) -> Unit>({}) }

    LaunchedEffect(sourceId, chapterId, reloadTick) {
        loading = true
        error = null
        try {
            startPage = (repository.startPageOf(sourceId, mangaId, chapterId) - 1).coerceAtLeast(0)
            val loaded = repository.loadChapter(sourceId, mangaId, chapterId, chapterNumber, force = reloadTick > 0)
            pages = loaded.pages
            servedBy = loaded.servedBy
            // A saved page past the end (the source re-uploaded the chapter with fewer pages) resumes
            // on the last page rather than off the end of the pager.
            startPage = startPage.coerceAtMost((loaded.pages.size - 1).coerceAtLeast(0))
            currentPage = startPage + 1
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }

    // A page that would not load may have an address that has expired (MangaDex keeps them for
    // minutes): ask for new ones, without leaving the page the reader is on.
    val refreshScope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val refreshPages: () -> Unit = {
        if (!refreshing) {
            refreshing = true
            refreshScope.launch {
                try {
                    val fresh = repository.loadChapter(sourceId, mangaId, chapterId, chapterNumber, force = true)
                    pages = fresh.pages
                    servedBy = fresh.servedBy
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The addresses already held stay: the tap has tried them again.
                } finally {
                    refreshing = false
                }
            }
        }
    }

    // Only needed for prev/next. Not knowing the next chapter is not the same as there being none:
    // the end of the chapter says which it is.
    LaunchedEffect(sourceId, mangaId, chaptersTick) {
        chaptersState = ChapterListState.LOADING
        chapters = try {
            repository.getChapterList(sourceId, mangaId, force = chaptersTick > 0)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        // A list without a single chapter, while one is being read, did not load either.
        chaptersState = if (chapters.isEmpty()) ChapterListState.FAILED else ChapterListState.LOADED
    }

    val nextChapter = remember(chapters, chapterId) { chapterAfter(chapters, chapterId, chapterNumber) }
    val previousChapter = remember(chapters, chapterId) { chapterBefore(chapters, chapterId, chapterNumber) }

    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(keepScreenOn) {
        view.keepScreenOn = keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    // Full screen while reading: the status and navigation bars leave with the reader's own
    // controls (a swipe from the edge peeks them), and always come back when the reader closes.
    val window = (view.context as? android.app.Activity)?.window
    DisposableEffect(showControls, window) {
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
        if (showControls) controller?.show(bars) else controller?.hide(bars)
        onDispose { controller?.show(bars) }
    }
    // In paged modes the outer thirds turn the page (respecting right-to-left); the middle, or any
    // tap in webtoon mode, shows and hides the controls.
    val onTap by rememberUpdatedState { at: Offset, size: IntSize ->
        val third = size.width / 3f
        when {
            !paged || !tapToTurn || zoom.isZoomed -> showControls = !showControls
            at.x < third -> turnPage(if (rtl) 1 else -1)
            at.x > size.width - third -> turnPage(if (rtl) -1 else 1)
            else -> showControls = !showControls
        }
    }

    // Pre-fetch the next few pages so page turns are instant.
    LaunchedEffect(pages, currentPage) {
        val loader = context.imageLoader
        pages.drop(currentPage).take(PREFETCH_PAGES).forEach { loader.enqueue(prefetchRequest(context, it, webtoon = !paged)) }
    }

    // Near the end of the chapter, download the whole next chapter into the disk cache so it
    // opens instantly and can be read with a poor connection.
    var nextPrefetched by remember(chapterId) { mutableStateOf(false) }
    LaunchedEffect(currentPage, nextChapter?.id) {
        val next = nextChapter ?: return@LaunchedEffect
        // At 80% of the chapter or three pages from its end, whichever comes first: long chapters
        // start early enough for the next one to be ready.
        val startAt = minOf(pages.size - 3, kotlin.math.ceil(pages.size * 0.8).toInt())
        if (nextPrefetched || pages.isEmpty() || currentPage < startAt) return@LaunchedEffect
        // Not on mobile data unless the reader asked for it (Library > Downloads).
        if (!com.mangapill.app.data.download.DownloadSettings.get(context).mayPrefetch()) return@LaunchedEffect
        nextPrefetched = true
        val nextPages = runCatching { repository.loadChapter(sourceId, mangaId, next.id, next.chapterNumber).pages }.getOrNull() ?: return@LaunchedEffect
        val loader = context.imageLoader
        nextPages.forEach { loader.enqueue(prefetchRequest(context, it, webtoon = !paged, keepInMemory = false)) }
    }

    // Persist reading progress whenever the visible page changes.
    LaunchedEffect(pages, currentPage) {
        if (pages.isEmpty()) return@LaunchedEffect
        repository.saveReadingHistory(
            sourceId,
            ReadingHistory(
                mangaId = mangaId,
                chapterId = chapterId,
                chapterNumber = chapterNumber,
                lastReadPage = currentPage,
                scrollPercentage = (currentPage.toFloat() / pages.size * 100f).coerceIn(0f, 100f)
            )
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
      Box(
        Modifier
            .fillMaxSize()
            .zoomable(zoom, onTap = { at, size -> onTap(at, size) }, onOverflow = { overflowHandler(it) })
      ) {
        when {
            loading -> CircularProgressIndicator(color = PurpleAccent, modifier = Modifier.align(Alignment.Center))

            error != null -> {
                val isOfflineOrSlow = error.orEmpty().contains("network", ignoreCase = true) ||
                    error.orEmpty().contains("internet", ignoreCase = true) ||
                    error.orEmpty().contains("timeout", ignoreCase = true) ||
                    error.orEmpty().contains("reach", ignoreCase = true)

                StateMessage(
                    icon = Icons.Default.CloudOff,
                    title = if (isOfflineOrSlow) "Slow or Offline Network" else "Couldn't load chapter",
                    message = if (isOfflineOrSlow)
                        "Network is slow or disconnected. You can retry, or return to read saved chapters from your library."
                    else error.orEmpty(),
                    modifier = Modifier.align(Alignment.Center),
                    actionLabel = "Try again",
                    onAction = { reloadTick++ },
                    secondaryActionLabel = if (isOfflineOrSlow) "Go to Library" else null,
                    onSecondaryAction = if (isOfflineOrSlow) onBack else null
                )
            }

            pages.isEmpty() -> {
                StateMessage(
                    icon = Icons.Default.CloudOff,
                    title = "No pages found",
                    message = "This chapter contains no readable pages from this source.",
                    modifier = Modifier.align(Alignment.Center),
                    actionLabel = "Retry",
                    onAction = { reloadTick++ },
                    secondaryActionLabel = "Go back",
                    onSecondaryAction = onBack
                )
            }

            readerMode == ReaderMode.WEBTOON -> {
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentPage - 1).coerceAtLeast(0))
                LaunchedEffect(listState, pages) {
                    // The end card is the item after the last page: it must not be saved as a page (resuming
                    // would open on the end card instead of the last page), same cap as the paged reader.
                    // Once the end card is in view the last page has been read, even when it is too short
                    // to reach the top of the screen.
                    snapshotFlow {
                        val atEnd = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == pages.size
                        if (atEnd) pages.size else (listState.firstVisibleItemIndex + 1).coerceAtMost(pages.size)
                    }.distinctUntilChanged().collect { currentPage = it }
                }
                SideEffect {
                    overflowHandler = { o -> listState.dispatchRawDelta(-o.y / zoom.scale) }
                }
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(pages, key = { _, p -> p.pageNumber }) { _, page ->
                        PageImageView(page, ContentScale.FillWidth, Modifier.fillMaxWidth(), minHeight = 480, tallStrip = true, onRetry = refreshPages)
                    }
                    // Clear of the controls at the bottom of the screen.
                    item {
                        Box(Modifier.navigationBarsPadding().padding(bottom = 56.dp)) { ChapterEndCard(nextChapter, chaptersState, onOpenChapter, onRetry = { chaptersTick++ }) }
                    }
                }
            }

            else -> {
                // One extra page after the last: the "next chapter" card, as at the end of a webtoon.
                val pageCount = pages.size + 1
                val pagerState = rememberPagerState(initialPage = (currentPage - 1).coerceIn(0, pages.lastIndex)) { pageCount }
                val pagerScope = rememberCoroutineScope()
                LaunchedEffect(pagerState, pages) {
                    snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect { currentPage = (it + 1).coerceAtMost(pages.size) }
                }
                SideEffect {
                    // Right to left the layout is mirrored, so a finger moving left goes back.
                    overflowHandler = { o -> pagerState.dispatchRawDelta(if (rtl) o.x else -o.x) }
                    turnPage = { step ->
                        val target = (pagerState.currentPage + step).coerceIn(0, pageCount - 1)
                        if (target != pagerState.currentPage) pagerScope.launch { pagerState.animateScrollToPage(target) }
                    }
                }
                LaunchedEffect(pagerState) {
                    snapshotFlow { pagerState.settledPage }.distinctUntilChanged().collect { zoom.reset() }
                }
                HorizontalPager(
                    state = pagerState,
                    reverseLayout = rtl,
                    userScrollEnabled = !zoom.isZoomed,
                    beyondBoundsPageCount = 1,
                    modifier = Modifier.fillMaxSize()
                ) { i ->
                    if (i < pages.size) {
                        PageImageView(pages[i], ContentScale.Fit, Modifier.fillMaxSize(), minHeight = 0, onRetry = refreshPages)
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ChapterEndCard(nextChapter, chaptersState, onOpenChapter, onRetry = { chaptersTick++ }) }
                    }
                }
            }
        }

      }

        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.8f))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                    Column {
                        Text(
                            text = "Chapter ${formatChapterNumber(chapterNumber)}",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.15f))
                        .clickable {
                            zoom.reset()
                            repository.prefs.setSeriesReaderMode(seriesKey, readerMode.next())
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(if (paged) Icons.Default.SwapHoriz else Icons.Default.SwapVert, contentDescription = "Reading mode", tint = PurpleAccent, modifier = Modifier.size(16.dp))
                    Text(
                        text = readerMode.label,
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = zoom.isZoomed,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 64.dp, end = 12.dp)
        ) {
            Text(
                text = "%.1fx  ·  Reset".format(zoom.scale),
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(PurpleAccent)
                    .clickable { zoom.reset() }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }

        AnimatedVisibility(
            visible = showControls && pages.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.8f))
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { previousChapter?.let(onOpenChapter) }, enabled = previousChapter != null) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "Previous chapter", tint = if (previousChapter != null) TextPrimary else TextMuted)
                }
                Text("Page $currentPage / ${pages.size}", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { nextChapter?.let(onOpenChapter) }, enabled = nextChapter != null) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Next chapter", tint = if (nextChapter != null) TextPrimary else TextMuted)
                }
            }
        }
    }
}

@Composable
private fun PageImageView(
    page: PageImage,
    scale: ContentScale,
    modifier: Modifier,
    minHeight: Int,
    tallStrip: Boolean = false,
    onRetry: () -> Unit = {}
) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    // Webtoon pages have no height limit of their own; see pageRequest.
    val maxWidth = if (tallStrip) context.resources.displayMetrics.widthPixels else 0
    val request = remember(page.imageUrl, attempt, maxWidth) { pageRequest(context, page, attempt, maxWidth) }
    val sizeModifier = if (minHeight > 0) modifier.height(minHeight.dp) else modifier

    SubcomposeAsyncImage(
        model = request,
        contentDescription = "Page ${page.pageNumber}",
        modifier = modifier,
        contentScale = scale,
        loading = {
            Box(sizeModifier.shimmer(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = PurpleAccent, modifier = Modifier.size(28.dp))
            }
        },
        error = {
            Box(sizeModifier.background(Color(0xFF17171A)).clickable { attempt++; onRetry() }, contentAlignment = Alignment.Center) {
                Text("Failed to load page ${page.pageNumber}. Tap to retry.", color = TextMuted, fontSize = 12.sp)
            }
        }
    )
}

internal enum class ChapterListState { LOADING, FAILED, LOADED }

@Composable
internal fun ChapterEndCard(next: Chapter?, list: ChapterListState, onOpen: (Chapter) -> Unit, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        if (next != null) {
            Text(
                text = "Next: Chapter ${formatChapterNumber(next.chapterNumber)}  ›",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(PurpleAccent)
                    .clickable { onOpen(next) }
                    .padding(horizontal = 24.dp, vertical = 14.dp)
            )
        } else when (list) {
            ChapterListState.LOADING -> Text("Looking for the next chapter…", color = TextMuted, fontSize = 13.sp)
            ChapterListState.LOADED -> Text("You're all caught up", color = TextMuted, fontSize = 13.sp)
            ChapterListState.FAILED -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Couldn't check for the next chapter", color = TextMuted, fontSize = 13.sp)
                Text(
                    text = "Try again",
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(PurpleAccent)
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 24.dp, vertical = 14.dp)
                )
            }
        }
    }
}

private const val PREFETCH_PAGES = 4

/** Tallest a webtoon strip is decoded: at screen width this stays well under the 100 MB Android will draw. */
private const val MAX_STRIP_HEIGHT_PX = 12_000

/**
 * A page fetched ahead of time. Decoded at the size it will be shown (the screen; webtoon strips to the
 * screen's width): unsized, a prefetch decoded the full original, and a long strip at that size is the
 * >100 MB bitmap pageRequest guards against. With [keepInMemory] false (the whole next chapter) it only
 * fills the disk cache: 20-40 decoded pages would push the pages being read out of the memory cache.
 */
private fun prefetchRequest(context: Context, page: PageImage, webtoon: Boolean, keepInMemory: Boolean = true): ImageRequest {
    val metrics = context.resources.displayMetrics
    return ImageRequest.Builder(context)
        .data(page.imageUrl)
        .apply {
            page.referer?.let { addHeader("Referer", it) }
            if (keepInMemory) {
                size(metrics.widthPixels, if (webtoon) MAX_STRIP_HEIGHT_PX else metrics.heightPixels)
                scale(coil.size.Scale.FIT)
            } else {
                // Downloaded to disk; the decode that follows is a throwaway thumbnail.
                size(64, 64)
                memoryCachePolicy(coil.request.CachePolicy.DISABLED)
            }
        }
        .build()
}

/**
 * [maxWidthPx] > 0 (webtoon mode): the page is decoded to fit that width and [MAX_STRIP_HEIGHT_PX].
 * Left to its own size, one very long strip becomes a bitmap of more than 100 MB, and drawing it
 * closes the app ("Canvas: trying to draw too large bitmap"); capped, it is only a little softer.
 */
private fun pageRequest(context: Context, page: PageImage, attempt: Int = 0, maxWidthPx: Int = 0): ImageRequest =
    ImageRequest.Builder(context)
        .data(page.imageUrl)
        .apply {
            if (maxWidthPx > 0) {
                size(maxWidthPx, MAX_STRIP_HEIGHT_PX)
                scale(coil.size.Scale.FIT)
            }
            page.referer?.let { addHeader("Referer", it) }
            // A retry must bypass the memory cache entry of the failed attempt.
            if (attempt > 0) setParameter("retry", attempt)
        }
        .crossfade(true)
        .build()

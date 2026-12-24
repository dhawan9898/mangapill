package com.mangapill.app.ui.screens.reader

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.material.icons.filled.SwapHoriz
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextOverflow
import com.mangapill.app.data.scraper.LocalScraper
import com.mangapill.app.data.repository.findChapter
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.platform.LocalConfiguration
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

/** Readers composed at once: two while one chapter's screen replaces another's. Main thread only. */
private var openReaders = 0

/** How far a page larger than the screen can be scrolled, and the screen's length that way. */
private class PageScroller(val state: ScrollState, val screen: Int)

/** A chapter on screen: in continuous reading the next ones follow the first. */
private data class Segment(val chapter: Chapter, val pages: List<PageImage>, val servedBy: String?)

/**
 * The webtoon strip is every segment's pages, each followed by one closing item (the next chapter's
 * heading, or the end card after the last). This is where each segment starts in it.
 */
private fun List<Segment>.offsetOf(segment: Int): Int = take(segment).sumOf { it.pages.size + 1 }

/** The segment an item of the strip belongs to, and its place within it (pages.size: the closing item). */
private fun List<Segment>.locate(index: Int): Pair<Int, Int> {
    var rest = index
    forEachIndexed { i, segment ->
        if (rest <= segment.pages.size) return i to rest
        rest -= segment.pages.size + 1
    }
    return lastIndex to last().pages.size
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
    val segments = remember { mutableStateListOf<Segment>() }
    /** The segment being read. */
    var at by remember { mutableIntStateOf(0) }
    // The chapter being read, kept so that a recreated screen reopens it rather than the one the
    // strip started from.
    var readingId by rememberSaveable(chapterId) { mutableStateOf(chapterId) }
    var readingNumber by rememberSaveable(chapterId) { mutableFloatStateOf(chapterNumber) }
    var chapters by remember { mutableStateOf<List<Chapter>>(emptyList()) }
    var chaptersState by remember { mutableStateOf(ChapterListState.LOADING) }
    var chaptersTick by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf<String?>(null) }
    // The mode is remembered across chapters and app restarts.
    val defaultMode by repository.prefs.readerMode.collectAsState()
    val seriesModes by repository.prefs.seriesReaderModes.collectAsState()
    val seriesKey = "$sourceId:$mangaId"
    // A series keeps the mode chosen for it (a webtoon stays vertical, a manga right to left).
    val readerMode = seriesModes[seriesKey] ?: defaultMode
    val keepScreenOn by repository.prefs.keepScreenOn.collectAsState()
    val tapToTurn by repository.prefs.tapToTurn.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val readerPrefs = remember(context) { ReaderPrefs.get(context) }
    val pageFit by readerPrefs.pageFit.collectAsState()
    val continuous by readerPrefs.continuous.collectAsState()
    val volumeKeys by readerPrefs.volumeKeys.collectAsState()
    val twoPages by readerPrefs.twoPages.collectAsState()
    val coverAlone by readerPrefs.coverAlone.collectAsState()
    val brightness by readerPrefs.brightness.collectAsState()
    val paged = readerMode != ReaderMode.WEBTOON
    val rtl = readerMode == ReaderMode.MANGA_RTL
    val configuration = LocalConfiguration.current
    val sideBySide = paged && pageFit == PageFit.SCREEN && when (twoPages) {
        TwoPages.ALWAYS -> true
        TwoPages.LANDSCAPE -> configuration.screenWidthDp > configuration.screenHeightDp
        TwoPages.NEVER -> false
    }
    // Set by the active reader branch: turns one page (or screenful) forward (+1) or back (-1).
    var turnPage by remember { mutableStateOf<(Int) -> Unit>({}) }
    // Set by the active reader branch: jumps to a page (1-based) of the chapter being read.
    var seekTo by remember { mutableStateOf<(Int) -> Unit>({}) }
    var showControls by remember { mutableStateOf(true) }
    var showChapters by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var currentPage by remember { mutableIntStateOf(1) }
    // The page numbers on screen: one, or two side by side.
    var visiblePages by remember { mutableStateOf(1..1) }
    val zoom = rememberZoomState()
    // Set by the active reader branch: scrolls the list / pager by whatever a zoomed pan couldn't use.
    var overflowHandler by remember { mutableStateOf<(Offset) -> Unit>({}) }

    val segment = segments.getOrNull(at)
    val pages = segment?.pages.orEmpty()
    val servedChapterId = segment?.chapter?.id ?: readingId
    val servedNumber = segment?.chapter?.chapterNumber ?: readingNumber

    LaunchedEffect(sourceId, chapterId, reloadTick) {
        loading = true
        error = null
        val id = readingId
        val number = readingNumber
        try {
            val saved = (repository.startPageOf(sourceId, mangaId, id) - 1).coerceAtLeast(0)
            val loaded = repository.loadChapter(sourceId, mangaId, id, number, force = reloadTick > 0)
            segments.clear()
            segments.add(Segment(Chapter(id, mangaId, number), loaded.pages, loaded.servedBy))
            at = 0
            // A saved page past the end (the source re-uploaded the chapter with fewer pages) resumes
            // on the last page rather than off the end of the pager.
            currentPage = saved.coerceAtMost((loaded.pages.size - 1).coerceAtLeast(0)) + 1
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendlyError(e)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(sourceId, mangaId) {
        title = repository.savedManga(sourceId, mangaId)?.title
        if (title == null) title = runCatching { repository.getMangaDetails(sourceId, mangaId).title }.getOrNull()
    }

    // A page that would not load may have an address that has expired (MangaDex keeps them for
    // minutes): ask for new ones, without leaving the page the reader is on.
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val refreshPages: (String) -> Unit = { id ->
        val old = segments.firstOrNull { it.chapter.id == id }
        if (!refreshing && old != null) {
            refreshing = true
            scope.launch {
                try {
                    val fresh = repository.loadChapter(sourceId, mangaId, id, old.chapter.chapterNumber, force = true)
                    val i = segments.indexOfFirst { it.chapter.id == id }
                    if (i >= 0) segments[i] = Segment(old.chapter, fresh.pages, fresh.servedBy)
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

    // For previous / next and the chapter list. Not knowing the next chapter is not the same as there
    // being none: the end of the chapter says which it is.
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

    val nextChapter = remember(chapters, servedChapterId) { chapterAfter(chapters, servedChapterId, servedNumber) }
    val previousChapter = remember(chapters, servedChapterId) { chapterBefore(chapters, servedChapterId, servedNumber) }

    // Continuous reading: near the end of the last chapter on screen, the next one is added under it.
    var appendFailed by remember { mutableStateOf<String?>(null) }
    val appendDue = !paged && continuous && segments.isNotEmpty() && at == segments.lastIndex &&
        currentPage >= pages.size - APPEND_WITHIN_PAGES && nextChapter != null && nextChapter.id != appendFailed
    LaunchedEffect(appendDue, nextChapter?.id) {
        val next = nextChapter ?: return@LaunchedEffect
        if (!appendDue) return@LaunchedEffect
        try {
            val loaded = repository.loadChapter(sourceId, mangaId, next.id, next.chapterNumber)
            if (segments.none { it.chapter.id == next.id }) segments.add(Segment(next, loaded.pages, loaded.servedBy))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // The end card still offers it, and opening it from there says what is wrong.
            appendFailed = next.id
        }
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
    // Screen-on and the reader's own brightness last while any reader is open. The next chapter's
    // reader is set up before this one goes, so the last one out restores them, not each one.
    DisposableEffect(window) {
        openReaders++
        onDispose {
            if (--openReaders == 0) {
                view.keepScreenOn = false
                window?.let { it.attributes = it.attributes.apply { screenBrightness = ReaderPrefs.SYSTEM_BRIGHTNESS } }
            }
        }
    }
    LaunchedEffect(keepScreenOn, brightness, window) {
        view.keepScreenOn = keepScreenOn
        window?.let { it.attributes = it.attributes.apply { screenBrightness = brightness } }
    }
    // Volume keys turn pages, except while a panel is open over the page.
    val panelOpen = showChapters || showOptions
    DisposableEffect(volumeKeys, panelOpen) {
        val handler: ((Boolean) -> Unit)? = if (volumeKeys && !panelOpen) { forward -> turnPage(if (forward) 1 else -1) } else null
        if (handler != null) ReaderKeys.onPageKey = handler
        onDispose { if (handler != null && ReaderKeys.onPageKey === handler) ReaderKeys.onPageKey = null }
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

    // The page-turning edges answer at once; double-tap zoom stays in the middle (and anywhere once zoomed).
    val turnsAtOnce by rememberUpdatedState { at: Offset, size: IntSize ->
        val third = size.width / 3f
        paged && tapToTurn && !zoom.isZoomed && (at.x < third || at.x > size.width - third)
    }

    // Pre-fetch the next few pages so page turns are instant.
    LaunchedEffect(pages, currentPage) {
        val loader = context.imageLoader
        pages.drop(currentPage).take(PREFETCH_PAGES).forEach { loader.enqueue(prefetchRequest(context, it, webtoon = !paged)) }
    }

    // Near the end of the chapter, download the whole next chapter into the disk cache so it
    // opens instantly and can be read with a poor connection.
    var nextPrefetched by remember(servedChapterId) { mutableStateOf(false) }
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
    LaunchedEffect(Unit) {
        var last: String? = null
        suspend fun save(chapter: Chapter, page: Int, count: Int) = repository.saveReadingHistory(
            sourceId,
            ReadingHistory(
                mangaId = mangaId,
                chapterId = chapter.id,
                chapterNumber = chapter.chapterNumber,
                lastReadPage = page,
                scrollPercentage = (page.toFloat() / count * 100f).coerceIn(0f, 100f)
            )
        )
        snapshotFlow { Triple(segments.getOrNull(at), at, currentPage) }.collect { (shown, index, page) ->
            if (shown == null || shown.pages.isEmpty()) return@collect
            // Scrolled on into a later chapter: the ones passed were read to their ends, however fast.
            val from = segments.indexOfFirst { it.chapter.id == last }
            if (from >= 0) for (i in from until index) save(segments[i].chapter, segments[i].pages.size, segments[i].pages.size)
            last = shown.chapter.id
            readingId = shown.chapter.id
            readingNumber = shown.chapter.chapterNumber
            save(shown.chapter, page.coerceAtMost(shown.pages.size), shown.pages.size)
        }
    }

    var sharing by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<java.io.File?>(null) }
    val toast: (String) -> Unit = { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/*")) { uri ->
        val file = pendingSave
        pendingSave = null
        if (uri != null && file != null) scope.launch {
            runCatching { PageExport.saveTo(context, file, uri) }.onSuccess { toast("Page saved") }.onFailure { toast("Could not save the page") }
        }
    }
    fun export(number: Int, share: Boolean) {
        val page = pages.getOrNull(number - 1) ?: return
        if (sharing) return
        sharing = true
        showOptions = false
        val name = "${title ?: "Mangapill"} ch ${formatChapterNumber(servedNumber)} p $number"
        scope.launch {
            try {
                val file = PageExport.file(context, page, name)
                when {
                    share -> context.startActivity(PageExport.shareIntent(context, file))
                    PageExport.canSaveToGallery -> {
                        PageExport.saveToGallery(context, file)
                        toast("Saved to Pictures/Mangapill")
                    }
                    else -> {
                        pendingSave = file
                        saveAs.launch(file.name)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(if (share) "Could not share the page" else "Could not save the page")
            } finally {
                sharing = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
      Box(
        Modifier
            .fillMaxSize()
            .zoomable(zoom, onTap = { at, size -> onTap(at, size) }, onOverflow = { overflowHandler(it) }, actsAtOnce = { at, size -> turnsAtOnce(at, size) })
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
                        "Network is slow or disconnected. You can retry, or go back and read saved chapters from your library."
                    else error.orEmpty(),
                    modifier = Modifier.align(Alignment.Center),
                    actionLabel = "Try again",
                    onAction = { reloadTick++ },
                    secondaryActionLabel = if (isOfflineOrSlow) "Go back" else null,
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
                // Not saved with the screen: a recreated reader holds only the chapter being read, where
                // a position in the longer strip would point past its end and count it as finished.
                val listState = remember { LazyListState(segments.offsetOf(at) + (currentPage - 1).coerceAtLeast(0)) }
                LaunchedEffect(listState) {
                    // A closing item must not be saved as a page (resuming would open on the end card
                    // instead of the last page), same cap as the paged reader. Once it is in view the
                    // last page has been read, even when it is too short to reach the top of the screen.
                    snapshotFlow {
                        if (segments.isEmpty()) return@snapshotFlow null
                        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@snapshotFlow null
                        val total = segments.offsetOf(segments.size)
                        if (lastVisible == total - 1) {
                            segments.lastIndex to segments.last().pages.size
                        } else {
                            val (i, page) = segments.locate(listState.firstVisibleItemIndex)
                            val count = segments[i].pages.size
                            i to if (segments.offsetOf(i) + count <= lastVisible) count else (page + 1).coerceAtMost(count)
                        }
                    }.distinctUntilChanged().collect { position ->
                        if (position != null) {
                            at = position.first
                            currentPage = position.second
                        }
                    }
                }
                SideEffect {
                    overflowHandler = { o -> listState.dispatchRawDelta(-o.y / zoom.scale) }
                    seekTo = { page -> scope.launch { listState.scrollToItem(segments.offsetOf(at) + page - 1) } }
                    turnPage = { step ->
                        val height = listState.layoutInfo.viewportSize.height
                        scope.launch { listState.animateScrollBy(step * height * SCREENFUL) }
                    }
                }
                // On a wide screen the strip keeps a readable width instead of blowing each panel up.
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    segments.forEachIndexed { i, shown ->
                        val id = shown.chapter.id
                        items(shown.pages, key = { "$id#${it.pageNumber}" }) { page ->
                            PageImageView(page, ContentScale.FillWidth, Modifier.widthIn(max = MAX_STRIP_WIDTH).fillMaxWidth(), minHeight = 480, decode = stripSize(context), onRetry = { refreshPages(id) })
                        }
                        item(key = "end:$id") {
                            val following = segments.getOrNull(i + 1)?.chapter
                            if (following != null) {
                                ChapterDivider(shown.chapter, following)
                            } else {
                                // Clear of the controls at the bottom of the screen.
                                Box(Modifier.navigationBarsPadding().padding(bottom = 96.dp)) {
                                    val next = chapterAfter(chapters, id, shown.chapter.chapterNumber)
                                    ChapterEndCard(next, chaptersState, onOpenChapter, onRetry = { chaptersTick++ })
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                // Pages found to be wider than tall: each is a spread already and stands alone.
                var wide by remember(servedChapterId) { mutableStateOf(emptySet<Int>()) }
                // Found but not yet regrouped for: pages move only while the pager is at rest.
                var foundWide by remember(servedChapterId) { mutableStateOf(emptySet<Int>()) }
                val shown = remember(pages.size, wide, sideBySide, coverAlone) {
                    if (sideBySide) spreads(pages.size, wide, coverAlone) else pages.indices.map { it..it }
                }
                // One extra after the last: the "next chapter" card, as at the end of a webtoon.
                val pageCount = shown.size + 1
                val pagerState = rememberPagerState(initialPage = spreadOf(shown, (currentPage - 1).coerceIn(0, pages.lastIndex))) { pageCount }
                // Pages that overflow the screen (fit width or height), by pager position.
                val scrollers = remember { mutableMapOf<Int, PageScroller>() }
                // The page being read (an index; pages.size on the end card). It outlives a regrouping (a wide
                // page, the screen turned), which changes what each pager position holds.
                var anchor by remember(pagerState) { mutableIntStateOf((currentPage - 1).coerceIn(0, pages.lastIndex)) }
                // Regrouping under a finger or a page turn would lose the turn.
                LaunchedEffect(pagerState, servedChapterId) {
                    snapshotFlow { if (pagerState.isScrollInProgress) null else foundWide }.collect { if (it != null) wide = it }
                }
                LaunchedEffect(pagerState, shown) {
                    try {
                        pagerState.scrollToPage(if (anchor > pages.lastIndex) shown.size else spreadOf(shown, anchor))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        // A finger took the pager first: progress must still be followed below.
                        currentCoroutineContext().ensureActive()
                    }
                    snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect {
                        val spread = shown[it.coerceAtMost(shown.lastIndex)]
                        if (it >= shown.size) anchor = pages.size else if (anchor !in spread) anchor = spread.first
                        visiblePages = spread.first + 1..spread.last + 1
                        // Progress goes by the later of two pages, so the last spread finishes the chapter.
                        currentPage = spread.last + 1
                    }
                }
                SideEffect {
                    // Right to left the layout is mirrored, so a finger moving left goes back.
                    overflowHandler = { o -> pagerState.dispatchRawDelta(if (rtl) o.x else -o.x) }
                    turnPage = { step ->
                        // The rest of a page that overflows the screen comes before the next one.
                        val page = scrollers[pagerState.currentPage]
                        val more = page != null && if (step > 0) page.state.value < page.state.maxValue else page.state.value > 0
                        val target = (pagerState.currentPage + step).coerceIn(0, pageCount - 1)
                        if (more) {
                            scope.launch { page!!.state.animateScrollBy(step * page.screen * SCREENFUL) }
                        } else if (target != pagerState.currentPage) {
                            scope.launch { pagerState.animateScrollToPage(target) }
                        }
                    }
                    seekTo = { page -> scope.launch { pagerState.scrollToPage(spreadOf(shown, (page - 1).coerceIn(0, pages.lastIndex))) } }
                }
                LaunchedEffect(pagerState) {
                    snapshotFlow { pagerState.settledPage }.distinctUntilChanged().collect { zoom.reset() }
                }
                HorizontalPager(
                    state = pagerState,
                    reverseLayout = rtl,
                    userScrollEnabled = !zoom.isZoomed,
                    beyondViewportPageCount = 1,
                    modifier = Modifier.fillMaxSize()
                ) { i ->
                    val spread = shown.getOrNull(i)
                    if (spread == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ChapterEndCard(nextChapter, chaptersState, onOpenChapter, onRetry = { chaptersTick++ }) }
                    } else if (sideBySide) {
                        SpreadPage(spread.map { pages[it] }, rtl, onWide = { page -> foundWide = foundWide + pages.indexOf(page) }, onRetry = { refreshPages(servedChapterId) })
                    } else {
                        PagedPage(pages[spread.first], pageFit, rtl, { if (it == null) scrollers.remove(i) else scrollers[i] = it }, onRetry = { refreshPages(servedChapterId) })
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                }
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    title?.let {
                        Text(it, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                        // Imported books are volumes and chapters named by their files, so their own label is shown.
                        text = (segment?.chapter?.title?.takeIf { sourceId == LocalScraper.ID } ?: "Chapter ${formatChapterNumber(servedNumber)}") + segment?.servedBy?.let { " · from $it" }.orEmpty(),
                        color = if (title == null) TextPrimary else TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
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
            ReaderBottomBar(
                page = currentPage,
                pageLabel = if (paged && visiblePages.first < visiblePages.last) "${visiblePages.first}–${visiblePages.last}" else "$currentPage",
                pageCount = pages.size,
                rtl = rtl,
                previous = previousChapter,
                next = nextChapter,
                onOpen = onOpenChapter,
                onSeek = { seekTo(it) },
                onChapters = { showChapters = true },
                onOptions = { showOptions = true }
            )
        }

        if (showChapters) {
            val progress by remember(sourceId, mangaId) { repository.seriesProgress(sourceId, mangaId) }.collectAsState(initial = null)
            val readIds = remember(chapters, progress) { progress?.readIds(chapters).orEmpty() }
            ReaderChapterList(
                chapters = chapters,
                state = chaptersState,
                currentId = findChapter(chapters, servedChapterId, servedNumber)?.id,
                readIds = readIds,
                oldestFirst = repository.prefs.isOldestFirst(seriesKey),
                onOpen = {
                    showChapters = false
                    onOpenChapter(it)
                },
                onRetry = { chaptersTick++ },
                onClose = { showChapters = false }
            )
        }

        if (showOptions) {
            ReaderOptions(
                prefs = readerPrefs,
                paged = paged,
                shownPages = if (paged && visiblePages.first < visiblePages.last) listOf(visiblePages.first, visiblePages.last) else listOf(currentPage),
                onShare = { export(it, share = true) },
                onSave = { export(it, share = false) },
                onClose = { showOptions = false }
            )
        }
    }
}

/** Where one chapter ends and the next begins in continuous reading. */
@Composable
private fun ChapterDivider(finished: Chapter, next: Chapter) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("End of chapter ${formatChapterNumber(finished.chapterNumber)}", color = TextMuted, fontSize = 12.sp)
        Text("Chapter ${formatChapterNumber(next.chapterNumber)}", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

/** Two pages (or a lone one) side by side, meeting in the middle; right to left puts the first on the right. */
@Composable
private fun SpreadPage(pages: List<PageImage>, rtl: Boolean, onWide: (PageImage) -> Unit, onRetry: () -> Unit) {
    val ordered = if (rtl) pages.asReversed() else pages
    Row(Modifier.fillMaxSize()) {
        ordered.forEachIndexed { i, page ->
            val alignment = when {
                ordered.size == 1 -> Alignment.Center
                i == 0 -> Alignment.CenterEnd
                else -> Alignment.CenterStart
            }
            key(page.pageNumber) {
                PageImageView(
                    page, ContentScale.Fit, Modifier.weight(1f).fillMaxHeight(), minHeight = 0,
                    alignment = alignment, onRetry = onRetry, onSize = { width, height -> if (width > height) onWide(page) }
                )
            }
        }
    }
}

/** One page of the paged reader, sized as [fit] says; what overflows the screen scrolls. */
@Composable
private fun PagedPage(page: PageImage, fit: PageFit, rtl: Boolean, onScroller: (PageScroller?) -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    when (fit) {
        PageFit.SCREEN -> PageImageView(page, ContentScale.Fit, Modifier.fillMaxSize(), minHeight = 0, onRetry = onRetry)
        PageFit.WIDTH -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val height = maxHeight
            Scrolls(scroll, constraints.maxHeight, onScroller)
            Box(Modifier.fillMaxSize().verticalScroll(scroll)) {
                Box(Modifier.fillMaxWidth().heightIn(min = height), contentAlignment = Alignment.Center) {
                    PageImageView(page, ContentScale.FillWidth, Modifier.fillMaxWidth(), minHeight = 480, decode = stripSize(context), onRetry = onRetry)
                }
            }
        }
        PageFit.HEIGHT -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = maxWidth
            Scrolls(scroll, constraints.maxWidth, onScroller)
            // A wide page starts where reading starts: its right side in right-to-left mode.
            Box(Modifier.fillMaxSize().horizontalScroll(scroll, reverseScrolling = rtl)) {
                Box(Modifier.fillMaxHeight().widthIn(min = width), contentAlignment = Alignment.Center) {
                    PageImageView(page, ContentScale.FillHeight, Modifier.fillMaxHeight(), minHeight = 0, decode = wideSize(context), onRetry = onRetry)
                }
            }
        }
    }
}

@Composable
private fun Scrolls(state: ScrollState, screen: Int, onScroller: (PageScroller?) -> Unit) {
    DisposableEffect(state, screen) {
        onScroller(PageScroller(state, screen))
        onDispose { onScroller(null) }
    }
}

/**
 * The most a page is decoded to when one side has no limit of its own; see pageRequest.
 */
private fun stripSize(context: Context) = context.resources.displayMetrics.let {
    stripDecodeSize(it.widthPixels, (MAX_STRIP_WIDTH.value * it.density).toInt())
}

private fun wideSize(context: Context) = wideDecodeSize(context.resources.displayMetrics.heightPixels)

/** A strip is decoded no wider than it is drawn, and no taller than keeps the bitmap drawable. */
internal fun stripDecodeSize(screenWidth: Int, widestStrip: Int): Pair<Int, Int> {
    val width = minOf(screenWidth, widestStrip).coerceAtLeast(1)
    return width to minOf(MAX_STRIP_HEIGHT_PX, MAX_PAGE_PIXELS / width)
}

/** The same for a page as tall as the screen that scrolls sideways. */
internal fun wideDecodeSize(screenHeight: Int): Pair<Int, Int> =
    minOf(MAX_STRIP_HEIGHT_PX, MAX_PAGE_PIXELS / screenHeight.coerceAtLeast(1)) to screenHeight

@Composable
private fun PageImageView(
    page: PageImage,
    scale: ContentScale,
    modifier: Modifier,
    minHeight: Int,
    decode: Pair<Int, Int>? = null,
    alignment: Alignment = Alignment.Center,
    onRetry: () -> Unit = {},
    /** The picture's own size, once it has loaded. */
    onSize: (width: Int, height: Int) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    val request = remember(page.imageUrl, attempt, decode) { pageRequest(context, page, attempt, decode) }
    val sizeModifier = if (minHeight > 0) modifier.height(minHeight.dp) else modifier

    SubcomposeAsyncImage(
        model = request,
        contentDescription = "Page ${page.pageNumber}",
        modifier = modifier,
        contentScale = scale,
        alignment = alignment,
        onSuccess = { onSize(it.result.drawable.intrinsicWidth, it.result.drawable.intrinsicHeight) },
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

/** Continuous reading adds the next chapter once this close to the end of the last one. */
private const val APPEND_WITHIN_PAGES = 3

/** The widest a webtoon strip is drawn. */
private val MAX_STRIP_WIDTH = 840.dp

/** How much of the screen a volume key scrolls in webtoon mode, so a line of text is never skipped. */
private const val SCREENFUL = 0.85f

/** Tallest a webtoon strip is decoded: at screen width this stays well under the 100 MB Android will draw. */
private const val MAX_STRIP_HEIGHT_PX = 12_000

/** 80 MB as a bitmap: Android refuses to draw one over 100 MB and closes the app. */
private const val MAX_PAGE_PIXELS = 20_000_000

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
                val (width, height) = if (webtoon) stripSize(context) else metrics.widthPixels to metrics.heightPixels
                size(width, height)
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
 * [decode] (webtoon strips, and paged fit width or height): the page is decoded to fit that box. Left
 * to its own size, one very long strip becomes a bitmap of more than 100 MB, and drawing it closes
 * the app ("Canvas: trying to draw too large bitmap"); capped, it is only a little softer.
 */
private fun pageRequest(context: Context, page: PageImage, attempt: Int = 0, decode: Pair<Int, Int>? = null): ImageRequest =
    ImageRequest.Builder(context)
        .data(page.imageUrl)
        .apply {
            if (decode != null) {
                size(decode.first, decode.second)
                scale(coil.size.Scale.FIT)
            }
            page.referer?.let { addHeader("Referer", it) }
            // A retry must bypass the memory cache entry of the failed attempt.
            if (attempt > 0) setParameter("retry", attempt)
        }
        .crossfade(true)
        .build()

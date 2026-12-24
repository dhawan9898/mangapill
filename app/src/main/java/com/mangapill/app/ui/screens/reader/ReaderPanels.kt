package com.mangapill.app.ui.screens.reader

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.ui.screens.details.formatChapterNumber
import com.mangapill.app.ui.theme.EmeraldStatus
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import kotlin.math.roundToInt

private val Panel = Color(0xFF101014)

/** Previous / page slider / next, the page number, and the buttons for the chapter list and options. */
@Composable
internal fun ReaderBottomBar(
    page: Int,
    /** The page or pages on screen, as written under the slider. */
    pageLabel: String,
    pageCount: Int,
    rtl: Boolean,
    previous: Chapter?,
    next: Chapter?,
    onOpen: (Chapter) -> Unit,
    onSeek: (Int) -> Unit,
    onChapters: () -> Unit,
    onOptions: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.8f))
            .navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        // Right to left, the whole row runs the other way: the next chapter is on the left.
        val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { previous?.let(onOpen) }, enabled = previous != null) {
                    Icon(
                        if (rtl) Icons.Default.ChevronRight else Icons.Default.ChevronLeft,
                        contentDescription = "Previous chapter", tint = if (previous != null) TextPrimary else TextMuted
                    )
                }
                // The page under the finger while it is dragged; the reader moves when it lets go.
                var dragged by remember { mutableStateOf<Float?>(null) }
                if (pageCount > 1) {
                    Slider(
                        value = dragged ?: page.toFloat(),
                        onValueChange = { dragged = it },
                        onValueChangeFinished = {
                            dragged?.let { onSeek(it.roundToInt()) }
                            dragged = null
                        },
                        valueRange = 1f..pageCount.toFloat(),
                        colors = SliderDefaults.colors(thumbColor = PurpleAccent, activeTrackColor = PurpleAccent),
                        modifier = Modifier.weight(1f).semantics { contentDescription = "Page slider" }
                    )
                } else {
                    Box(Modifier.weight(1f))
                }
                dragged?.let {
                    Text("${it.roundToInt()}", color = PurpleAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                }
                IconButton(onClick = { next?.let(onOpen) }, enabled = next != null) {
                    Icon(
                        if (rtl) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
                        contentDescription = "Next chapter", tint = if (next != null) TextPrimary else TextMuted
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onChapters) {
                Icon(Icons.Default.FormatListNumbered, contentDescription = "Chapter list", tint = TextPrimary)
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text("Page $pageLabel / $pageCount", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            IconButton(onClick = onOptions) {
                Icon(Icons.Default.Tune, contentDescription = "Reader options", tint = TextPrimary)
            }
        }
    }
}

/** Every chapter of the series over the reader, opened at the one being read. */
@Composable
internal fun ReaderChapterList(
    chapters: List<Chapter>,
    state: ChapterListState,
    currentId: String?,
    readIds: Set<String>,
    oldestFirst: Boolean,
    onOpen: (Chapter) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)
    val shown = remember(chapters, oldestFirst) { if (oldestFirst) chapters.reversed() else chapters }
    Column(
        Modifier
            .fillMaxSize()
            .background(Panel)
            // Taps must not reach the page underneath.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        PanelHeader("Chapters", onClose)
        if (shown.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (state == ChapterListState.LOADING) "Loading chapters…" else "Couldn't load the chapter list",
                    color = TextMuted, fontSize = 13.sp
                )
                if (state == ChapterListState.FAILED) PanelButton("Try again", onRetry)
            }
        } else {
            val at = remember(shown) { shown.indexOfFirst { it.id == currentId }.coerceAtLeast(0) }
            LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = (at - 2).coerceAtLeast(0))) {
                items(shown, key = { it.id }) { chapter ->
                    val current = chapter.id == currentId
                    val read = chapter.id in readIds
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (current) PurpleAccent.copy(alpha = 0.22f) else Color.Transparent)
                            .clickable { if (current) onClose() else onOpen(chapter) }
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                chapterLabel(chapter),
                                color = if (read && !current) TextMuted else TextPrimary,
                                fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            if (current) Text("Reading now", color = PurpleAccent, fontSize = 11.sp)
                        }
                        if (read) Icon(Icons.Default.CheckCircle, contentDescription = "Read", tint = EmeraldStatus)
                    }
                }
            }
        }
    }
}

private fun chapterLabel(chapter: Chapter): String {
    val number = "Chapter ${formatChapterNumber(chapter.chapterNumber)}"
    val title = chapter.title
    return when {
        title == null -> number
        chapter.chapterNumber <= 0f -> title
        title.startsWith("Chapter", ignoreCase = true) -> number
        else -> "$number · $title"
    }
}

/** Brightness, page fit, volume keys, continuous reading, and save or share of the page on screen. */
@Composable
internal fun ReaderOptions(
    prefs: ReaderPrefs,
    paged: Boolean,
    /** The page numbers on screen: each can be shared or saved. */
    shownPages: List<Int>,
    onShare: (Int) -> Unit,
    onSave: (Int) -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)
    val brightness by prefs.brightness.collectAsState()
    val fit by prefs.pageFit.collectAsState()
    val volumeKeys by prefs.volumeKeys.collectAsState()
    val continuous by prefs.continuous.collectAsState()
    val twoPages by prefs.twoPages.collectAsState()
    val coverAlone by prefs.coverAlone.collectAsState()
    Box(
        Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .background(Panel)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding()
                // Small phones and landscape: the panel scrolls rather than cutting its last rows off.
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp)
        ) {
            PanelHeader("Reader options", onClose)
            val own = brightness >= 0f
            OptionSwitch("Use the phone's brightness", !own) { system ->
                prefs.setBrightness(if (system) ReaderPrefs.SYSTEM_BRIGHTNESS else DEFAULT_OWN_BRIGHTNESS)
            }
            if (own) {
                Slider(
                    value = brightness,
                    onValueChange = prefs::setBrightness,
                    valueRange = ReaderPrefs.MIN_BRIGHTNESS..1f,
                    colors = SliderDefaults.colors(thumbColor = PurpleAccent, activeTrackColor = PurpleAccent),
                    modifier = Modifier.padding(horizontal = 20.dp).semantics { contentDescription = "Brightness" }
                )
            }
            if (paged) {
                Text("Page fit", color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
                Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageFit.entries.forEach { option ->
                        PanelButton(option.label, { prefs.setPageFit(option) }, Modifier.weight(1f), selected = option == fit)
                    }
                }
                if (fit == PageFit.SCREEN) {
                    Text("Two pages side by side", color = TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
                    Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TwoPages.entries.forEach { option ->
                            PanelButton(option.label, { prefs.setTwoPages(option) }, Modifier.weight(1f), selected = option == twoPages)
                        }
                    }
                    if (twoPages != TwoPages.NEVER) OptionSwitch("First page on its own", coverAlone, prefs::setCoverAlone)
                }
            } else {
                OptionSwitch("Carry on into the next chapter", continuous, prefs::setContinuous)
            }
            OptionSwitch("Turn pages with the volume keys", volumeKeys, prefs::setVolumeKeys)
            shownPages.forEach { page ->
                Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PanelButton("Share page $page", { onShare(page) }, Modifier.weight(1f))
                    PanelButton("Save page $page", { onSave(page) }, Modifier.weight(1f))
                }
            }
        }
    }
}

private const val DEFAULT_OWN_BRIGHTNESS = 0.5f

@Composable
private fun PanelHeader(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close $title", tint = TextPrimary) }
    }
}

@Composable
private fun OptionSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.heightIn(min = 52.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = PurpleAccent))
    }
}

@Composable
private fun PanelButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false) {
    Box(
        modifier
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) PurpleAccent else Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (selected) Color.White else TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

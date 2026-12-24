package com.mangapill.app.ui.screens.library

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.NetworkWifi
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.download.DownloadSettings
import com.mangapill.app.data.download.DownloadState
import com.mangapill.app.data.download.DownloadedChapter
import com.mangapill.app.data.download.DownloadedTitle
import com.mangapill.app.data.imports.LocalTitle
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.components.ConfirmDialog
import com.mangapill.app.ui.components.SettingsCard
import com.mangapill.app.ui.components.CardDivider
import com.mangapill.app.ui.components.SectionLabel
import com.mangapill.app.ui.components.StateMessage
import com.mangapill.app.ui.components.ToggleRow
import com.mangapill.app.ui.components.formatSize
import com.mangapill.app.ui.components.glass.liquidGlass
import com.mangapill.app.ui.navigation.bottomContentPadding
import com.mangapill.app.ui.screens.details.formatChapterNumber
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "On device": the imported files, then everything saved for offline reading and on its way: by title,
 * with sizes, the queue's state, delete and retry, and the two choices about mobile data.
 */
@Composable
fun DownloadsTab(
    repository: MangaRepository,
    onMangaSelect: (Manga) -> Unit,
    onReadChapter: (Manga, Chapter) -> Unit,
    onBrowse: () -> Unit,
    onImport: () -> Unit = {}
) {
    val downloads = repository.downloads ?: return
    val context = LocalContext.current
    val settings = remember { DownloadSettings.get(context) }
    val states by downloads.states.collectAsState()
    val used by downloads.usedBytes.collectAsState()
    val wifiOnly by settings.wifiOnly.collectAsState()
    val prefetchOnMobile by settings.prefetchOnMobile.collectAsState()
    var titles by remember { mutableStateOf<List<Pair<DownloadedTitle, Manga?>>?>(null) }
    var openFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Pair<DownloadedTitle, Manga?>?>(null) }

    // Reloaded as chapters come, go and progress, at most twice a second. Collected, not restarted
    // on each change: a busy queue must not keep cancelling the load before it finishes.
    LaunchedEffect(downloads) {
        downloads.states.collect {
            titles = repository.downloadedTitles()
            delay(500)
        }
    }

    val local = repository.local
    var imported by remember { mutableStateOf<List<LocalTitle>?>(null) }
    var deletingImport by remember { mutableStateOf<LocalTitle?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(local) {
        local?.version?.collect { imported = local.titles() }
    }

    val list = titles ?: return
    val queued = states.values.count { it is DownloadState.Queued || it is DownloadState.Running }
    val running = states.values.count { it is DownloadState.Running }
    val failed = states.values.count { it is DownloadState.Failed }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomContentPadding()),
        modifier = Modifier.fillMaxSize()
    ) {
        imported?.let { importedFiles(it, onMangaSelect, onDelete = { title -> deletingImport = title }, onImport) }
        if (local != null) item(key = "downloads-label") { SectionLabel("Downloaded chapters", Modifier.padding(top = 10.dp)) }
        if (queued > 0 || failed > 0) {
            item(key = "queue") {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        when {
                            running > 0 -> "Downloading $running · ${queued - running} waiting"
                            queued > 0 && !settings.mayDownload() -> "$queued waiting for Wi-Fi"
                            queued > 0 && !settings.isOnline() -> "$queued waiting for a connection"
                            queued > 0 -> "$queued waiting"
                            else -> ""
                        } + if (failed > 0) (if (queued > 0) " · " else "") + "$failed failed" else "",
                        color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                    )
                    Row {
                        if (failed > 0) TextButton(onClick = downloads::retryFailed) { Text("Retry failed", color = PurpleAccent) }
                        TextButton(onClick = downloads::cancelAll) {
                            Text(if (queued > 0) "Cancel all" else "Clear failed", color = TextSecondary)
                        }
                    }
                }
            }
        }
        if (list.isEmpty()) {
            item(key = "empty") {
                StateMessage(
                    icon = Icons.Default.DownloadForOffline,
                    title = "Nothing downloaded",
                    message = "Tap the download icon next to a chapter to read it without a connection.",
                    actionLabel = "Browse manga",
                    onAction = onBrowse,
                    actionIcon = null
                )
            }
        } else {
            item(key = "used") {
                Text("${formatSize(used)} used", color = TextMuted, fontSize = 12.sp)
            }
        }
        list.forEach { entry ->
            val (title, manga) = entry
            val open = openFolder == title.folder
            item(key = title.folder) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .liquidGlass(RoundedCornerShape(18.dp), 0.06f)
                        .clickable { openFolder = if (open) null else title.folder }
                        .padding(start = 14.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (open) "Hide chapters" else "Show chapters",
                        tint = TextSecondary
                    )
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(
                            manga?.title ?: "Unknown title",
                            color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        val saved = title.chapters.count { it.state is DownloadState.Done }
                        Text(
                            "$saved of ${title.chapters.size} saved · ${formatSize(title.chapters.sumOf { it.bytes })}",
                            color = TextSecondary, fontSize = 12.sp
                        )
                    }
                    if (manga != null) TextButton(onClick = { onMangaSelect(manga) }) { Text("Open", color = PurpleAccent) }
                    IconButton(onClick = { deleting = entry }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete downloads of ${manga?.title ?: "this title"}", tint = TextMuted)
                    }
                }
            }
            if (open) {
                items(title.chapters, key = { it.key }) { item ->
                    ChapterLine(
                        item,
                        onClick = {
                            val chapter = item.chapter
                            val sourceId = title.sourceId
                            val mangaId = title.mangaId
                            when (item.state) {
                                is DownloadState.Done -> if (manga != null && chapter != null) onReadChapter(manga, chapter)
                                // No chapter list is passed: the one saved with the title stays as it is.
                                is DownloadState.Failed ->
                                    if (chapter != null && sourceId != null && mangaId != null) {
                                        repository.downloadChapter(sourceId, mangaId, chapter, emptyList())
                                    } else {
                                        downloads.retryFailed()
                                    }
                                else -> Toast.makeText(context, "Not downloaded yet", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onRemove = { downloads.removeByKey(item.key) }
                    )
                }
            }
        }
        // Last, so the downloads themselves are on screen first.
        item(key = "settings") {
            SettingsCard {
                ToggleRow(
                    Icons.Outlined.NetworkWifi,
                    "Download on Wi-Fi only",
                    "Queued chapters wait while the phone is on mobile data.",
                    wifiOnly,
                    settings::setWifiOnly
                )
                CardDivider()
                ToggleRow(
                    Icons.Outlined.SignalCellularAlt,
                    "Load next chapter on mobile data",
                    "While reading, fetch the following chapter ahead of time even without Wi-Fi.",
                    prefetchOnMobile,
                    settings::setPrefetchOnMobile
                )
            }
        }
    }

    deletingImport?.let { title ->
        DeleteTitleDialog(
            title.name, title.books.size,
            onConfirm = {
                deletingImport = null
                scope.launch {
                    if (local?.deleteTitle(title.seriesId) == false) Toast.makeText(context, DELETE_FAILED, Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = { deletingImport = null }
        )
    }

    deleting?.let { (title, manga) ->
        ConfirmDialog(
            title = "Delete downloads?",
            message = "${title.chapters.size} chapters of ${manga?.title ?: "this title"} will no longer be available offline.",
            confirmLabel = "Delete",
            onConfirm = {
                deleting = null
                downloads.removeKeys(title.chapters.map { it.key })
            },
            onDismiss = { deleting = null }
        )
    }
}

@Composable
internal fun ChapterLine(item: DownloadedChapter, onClick: () -> Unit, onRemove: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    val name = item.chapter?.let { "Chapter ${formatChapterNumber(it.chapterNumber)}" } ?: "Saved chapter"
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                when (val s = item.state) {
                    is DownloadState.Done -> formatSize(item.bytes)
                    is DownloadState.Queued -> "Waiting"
                    is DownloadState.Running -> if (s.total > 0) "Page ${s.done} of ${s.total}" else "Starting"
                    is DownloadState.Failed -> "${s.message} · Tap to retry"
                },
                color = if (item.state is DownloadState.Failed) androidx.compose.ui.graphics.Color(0xFFE5484D) else TextSecondary,
                fontSize = 11.sp
            )
        }
        // A finished download is only removed after asking; one in progress just stops.
        IconButton(onClick = { if (item.state is DownloadState.Done) confirming = true else onRemove() }) {
            Icon(Icons.Default.Close, contentDescription = "Remove $name", tint = TextMuted, modifier = Modifier.size(18.dp))
        }
    }
    if (confirming) {
        ConfirmDialog(
            title = "Remove download?",
            message = "$name will no longer be available offline.",
            confirmLabel = "Remove",
            onConfirm = {
                confirming = false
                onRemove()
            },
            onDismiss = { confirming = false }
        )
    }
}

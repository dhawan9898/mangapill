package com.mangapill.app.ui.screens.settings

import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.outlined.RestartAlt
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.LinearProgressIndicator
import com.mangapill.app.ui.theme.AppTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.imageLoader
import com.mangapill.app.data.model.ReaderMode
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.update.AppUpdateService
import com.mangapill.app.data.update.UpdateInfo
import com.mangapill.app.ui.components.ActionRow
import com.mangapill.app.ui.components.CardDivider
import com.mangapill.app.ui.components.ConfirmDialog
import com.mangapill.app.ui.components.PillButton
import com.mangapill.app.ui.components.ScreenHeader
import com.mangapill.app.ui.components.SectionLabel
import com.mangapill.app.ui.components.SegmentedControl
import com.mangapill.app.ui.components.SettingsCard
import com.mangapill.app.ui.components.ToggleRow
import com.mangapill.app.ui.navigation.bottomContentPadding
import com.mangapill.app.ui.theme.AccentSoft
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.ReportProblem

/** Settings, laid out like AniStream's and CineStream's: Appearance, Reader, Sources, Downloads, Data, About (with updates). */
@OptIn(coil.annotation.ExperimentalCoilApi::class)
@Composable
fun SettingsScreen(repository: MangaRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = repository.prefs
    val theme by prefs.theme.collectAsState()
    val clearGlass by prefs.clearGlass.collectAsState()
    val reduceMotion by prefs.reduceMotion.collectAsState()
    var problems by remember { mutableStateOf(com.mangapill.app.data.ErrorReporter.recentProblems()) }
    val notInterested by prefs.notInterested.collectAsState()
    val readerMode by prefs.readerMode.collectAsState()
    val seriesModes by prefs.seriesReaderModes.collectAsState()
    val keepScreenOn by prefs.keepScreenOn.collectAsState()
    val tapToTurn by prefs.tapToTurn.collectAsState()
    val recents by prefs.recentSearches.collectAsState()
    val history by remember { repository.historyEntries() }.collectAsState(initial = emptyList())
    val library by remember { repository.bookmarkedManga() }.collectAsState(initial = emptyList())

    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var cacheTick by remember { mutableStateOf(0) }
    LaunchedEffect(cacheTick) {
        cacheBytes = withContext(Dispatchers.IO) { context.imageLoader.diskCache?.size }
    }
    val downloads = repository.downloads
    val downloadStates by remember(downloads) {
        downloads?.states ?: kotlinx.coroutines.flow.MutableStateFlow<Map<String, com.mangapill.app.data.download.DownloadState>>(emptyMap())
    }.collectAsState()
    var downloadBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(downloadStates) {
        downloadBytes = withContext(Dispatchers.IO) { downloads?.sizeBytes() }
    }
    var crashReport by remember { mutableStateOf(com.mangapill.app.data.CrashLog.read(context.filesDir)) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }

    val appUpdates = (context.applicationContext as com.mangapill.app.MangapillApp).appUpdates
    // Found by the daily check or by the button below; shown at the top until it is installed.
    val updateInfo by appUpdates.available.collectAsState()
    val autoUpdates by appUpdates.automatic.collectAsState()
    var updateChecking by remember { mutableStateOf(false) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableStateOf<Float?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }

    val scroll = rememberScrollState()
    // Once per release: coming back to Settings keeps the place.
    var broughtUp by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(updateInfo?.version) {
        val version = updateInfo?.version ?: return@LaunchedEffect
        if (version != broughtUp) {
            broughtUp = version
            scroll.scrollTo(0)
        }
    }

    // Centred and capped on tablets and in landscape, instead of rows stretched edge to edge.
    Column(Modifier.fillMaxSize().statusBarsPadding().wrapContentWidth().widthIn(max = 640.dp)) {
        ScreenHeader(
            "Settings",
            trailing = {
                AccountButton((context.applicationContext as com.mangapill.app.MangapillApp).cloud)
            }
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp)
                .padding(top = 18.dp, bottom = bottomContentPadding()),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            // A release found: offered first, where the Home notice leads.
            updateInfo?.let { info ->
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Version ${info.version}", color = PurpleAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            if (info.publishedAt != null) {
                                Text(info.publishedAt.substringBefore("T"), color = TextMuted, fontSize = 11.sp)
                            }
                        }
                        if (info.releaseNotes.isNotBlank()) {
                            Text(info.releaseNotes, color = TextSecondary, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(vertical = 6.dp))
                        }
                        updateProgress?.let { pct ->
                            LinearProgressIndicator(
                                progress = { pct },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = PurpleAccent,
                                trackColor = Color.White.copy(alpha = 0.2f)
                            )
                            Text("Downloading: ${(pct * 100).toInt()}%", color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                        updateStatus?.takeIf { it.startsWith("Update") }?.let {
                            Text(it, color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                        }
                        Spacer(Modifier.height(10.dp))
                        PillButton(
                            label = if (updateDownloading) "Downloading…" else "Download & install",
                            onClick = {
                                if (!updateDownloading) {
                                    scope.launch {
                                        updateDownloading = true
                                        updateProgress = 0f
                                        val res = AppUpdateService.downloadAndInstallApk(context, info.apkUrl, info.size) { pct ->
                                            updateProgress = pct
                                        }
                                        if (res.isFailure) {
                                            updateStatus = "Update failed: ${com.mangapill.app.data.ErrorText.describeUpdate(res.exceptionOrNull())}"
                                            com.mangapill.app.data.ErrorReporter.report("update", "Update failed: ${res.exceptionOrNull()?.message}", res.exceptionOrNull())
                                        } else {
                                            updateStatus = "Update downloaded. Opening the installer…"
                                        }
                                        updateDownloading = false
                                        updateProgress = null
                                    }
                                }
                            },
                            icon = Icons.Outlined.CloudDownload,
                            background = PurpleAccent,
                            contentColor = Color.White,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Spacer(Modifier.height(26.dp))
            }
            SectionLabel("Appearance")
            SettingsCard {
                Column(Modifier.padding(16.dp)) {
                    Text("Theme", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 12.dp))
                    SegmentedControl(
                        options = AppTheme.entries.map { it.label },
                        selectedIndex = theme.ordinal,
                        onSelect = { prefs.setTheme(AppTheme.entries[it]) }
                    )
                }
                CardDivider()
                ToggleRow(
                    Icons.Outlined.WaterDrop,
                    "Transparent Glass",
                    "Floating bars, buttons and tiles turn see-through instead of frosted.",
                    clearGlass,
                    prefs::setClearGlass
                )
                CardDivider()
                ToggleRow(
                    Icons.Outlined.Air,
                    "Reduce motion",
                    "Screens change without sliding or scaling.",
                    reduceMotion,
                    prefs::setReduceMotion
                )
            }

            Spacer(Modifier.height(26.dp))
            SectionLabel("Reader")
            SettingsCard {
                Column(Modifier.padding(16.dp)) {
                    Text("Reading mode", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Series open this way unless you switched their mode in the reader, which is remembered for that series.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 2.dp, bottom = 12.dp)
                    )
                    SegmentedControl(
                        options = ReaderMode.entries.map { it.label },
                        selectedIndex = readerMode.ordinal,
                        onSelect = { prefs.setReaderMode(ReaderMode.entries[it]) }
                    )
                }
                if (seriesModes.isNotEmpty()) {
                    CardDivider()
                    ActionRow(
                        Icons.Outlined.RestartAlt,
                        "Use this mode for every series",
                        "Forgets the modes remembered for single series.",
                        onClick = prefs::clearSeriesReaderModes,
                        trailing = "${seriesModes.size}"
                    )
                }
                CardDivider()
                ToggleRow(
                    Icons.Outlined.TouchApp,
                    "Tap edges to turn pages",
                    "In paged modes, tap the left or right side to go back or forward.",
                    tapToTurn,
                    prefs::setTapToTurn
                )
                CardDivider()
                ToggleRow(
                    Icons.Outlined.LightMode,
                    "Keep screen on",
                    "The screen stays awake while a chapter is open.",
                    keepScreenOn,
                    prefs::setKeepScreenOn
                )
                CardDivider()
                ActionRow(
                    Icons.Outlined.ThumbDown,
                    "Not interested",
                    if (notInterested.isEmpty()) "Titles you hide from suggestions appear here." else "Tap to suggest the ${notInterested.size} hidden titles again.",
                    onClick = if (notInterested.isEmpty()) null else prefs::clearNotInterested,
                    trailing = if (notInterested.isEmpty()) "None" else "${notInterested.size}"
                )
                CardDivider()
                ActionRow(
                    Icons.Outlined.AutoStories,
                    "Reading tips",
                    "Double-tap or pinch to zoom. Long-press a cover for a quick look and its chapters.",
                    onClick = null
                )
            }

            Spacer(Modifier.height(26.dp))
            SectionLabel("New chapters")
            NewChapterSettings(repository)

            Spacer(Modifier.height(26.dp))
            SectionLabel("Sources")
            // Source status: how each source answered this session (switched-off ones say so).
            val health by repository.sourceHealth.collectAsState()
            val remoteOff by prefs.remoteDisabledSources.collectAsState()
            SettingsCard {
                repository.sources.forEachIndexed { i, src ->
                    if (i > 0) CardDivider()
                    val h = health[src.id] ?: com.mangapill.app.data.repository.SourceHealth()
                    ActionRow(
                        Icons.Outlined.Public,
                        src.name,
                        when {
                            src.id in remoteOff -> "Switched off for now: it stopped working for everyone"
                            h.state == com.mangapill.app.data.repository.SourceHealth.State.UNKNOWN -> "Not used yet this session"
                            else -> "${h.ok} answered, ${h.failed} failed this session"
                        },
                        onClick = null,
                        trailing = if (src.id in remoteOff) "Off" else h.state.label
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            OpdsServersCard(repository)

            if (downloads != null) {
                Spacer(Modifier.height(26.dp))
                SectionLabel("Downloads")
                SettingsCard {
                    ActionRow(
                        Icons.Outlined.CloudDownload,
                        "Remove downloaded chapters",
                        "Frees the space used by chapters saved for offline reading. Single chapters are removed from a title's page.",
                        onClick = if ((downloadBytes ?: 0L) == 0L) null else ({ confirm = Confirm.DOWNLOADS }),
                        danger = (downloadBytes ?: 0L) > 0L,
                        trailing = downloadBytes?.takeIf { it > 0L }?.let { formatBytes(it) }
                    )
                }
            }

            Spacer(Modifier.height(26.dp))
            SectionLabel("Backup")
            BackupSettings(repository)

            Spacer(Modifier.height(26.dp))
            SectionLabel("Data")
            SettingsCard {
                ActionRow(
                    Icons.Outlined.ReportProblem,
                    "Recent problems",
                    if (problems.isEmpty()) "Nothing has gone wrong lately." else "What failed lately, kept on this device. Tap to clear.",
                    onClick = if (problems.isEmpty()) null else ({ com.mangapill.app.data.ErrorReporter.clearRecentProblems(); problems = emptyList() }),
                    trailing = problems.size.takeIf { it > 0 }?.toString()
                )
                problems.take(5).forEach { p ->
                    Text(
                        "${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(p.at))} · ${p.message}${if (p.count > 1) " (${p.count}×)" else ""}",
                        color = TextMuted, fontSize = 11.sp, maxLines = 2,
                        modifier = Modifier.padding(start = 60.dp, end = 16.dp, bottom = 8.dp)
                    )
                }
                CardDivider()
                ActionRow(
                    Icons.AutoMirrored.Outlined.ManageSearch,
                    "Clear search history",
                    "Removes the recent searches on the Search tab.",
                    onClick = if (recents.isEmpty()) null else ({
                        prefs.clearRecentSearches()
                        Toast.makeText(context, "Search history cleared", Toast.LENGTH_SHORT).show()
                    }),
                    trailing = recents.size.takeIf { it > 0 }?.toString()
                )
                CardDivider()
                ActionRow(
                    Icons.Outlined.DeleteSweep,
                    "Clear reading history",
                    "Forgets where you stopped in every title.",
                    onClick = if (history.isEmpty()) null else ({ confirm = Confirm.HISTORY }),
                    danger = history.isNotEmpty(),
                    trailing = history.size.takeIf { it > 0 }?.toString()
                )
                CardDivider()
                ActionRow(
                    Icons.Outlined.BookmarkRemove,
                    "Clear My List",
                    "Removes every saved title from your library.",
                    onClick = if (library.isEmpty()) null else ({ confirm = Confirm.LIBRARY }),
                    danger = library.isNotEmpty(),
                    trailing = library.size.takeIf { it > 0 }?.toString()
                )
                CardDivider()
                ActionRow(
                    Icons.Outlined.Image,
                    "Clear image cache",
                    "Frees the space used by covers and prefetched pages. They download again when needed.",
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                context.imageLoader.diskCache?.clear()
                                context.imageLoader.memoryCache?.clear()
                            }
                            cacheTick++
                            Toast.makeText(context, "Image cache cleared", Toast.LENGTH_SHORT).show()
                        }
                    },
                    trailing = cacheBytes?.let { formatBytes(it) }
                )
                crashReport?.let { report ->
                    CardDivider()
                    ActionRow(
                        Icons.Outlined.BugReport,
                        "Copy last crash report",
                        "The app closed unexpectedly earlier. Copies what happened so it can be sent to the developer.",
                        onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(report))
                            com.mangapill.app.data.CrashLog.clear(context.filesDir)
                            crashReport = null
                            Toast.makeText(context, "Crash report copied", Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }

            Spacer(Modifier.height(26.dp))
            SectionLabel("About")
            SettingsCard {
                ActionRow(Icons.Outlined.Info, "Mangapill", "Manga, manhwa and manhua in one place.", onClick = null, trailing = "v$version")
                CardDivider()
                ActionRow(
                    Icons.Outlined.Refresh,
                    "Check for updates",
                    if (updateChecking) "Checking…" else "Installed: v$version",
                    onClick = if (updateChecking || updateDownloading) null else ({
                        scope.launch {
                            updateChecking = true
                            updateStatus = null
                            try {
                                val info = AppUpdateService.checkForUpdate("dhawan9898/mangapill", version)
                                appUpdates.record(info)
                                if (info == null) updateStatus = "Mangapill is up to date."
                            } catch (e: Exception) {
                                updateStatus = "Could not check for updates: ${com.mangapill.app.data.ErrorText.describeUpdate(e)}"
                                com.mangapill.app.data.ErrorReporter.report("update", "Update check failed: ${e.message}", e)
                            } finally {
                                updateChecking = false
                            }
                        }
                    }),
                    trailing = updateInfo?.let { "v${it.version} available" }
                )
                CardDivider()
                ToggleRow(
                    Icons.Outlined.Refresh,
                    "Check automatically",
                    "Looks for a new version once a day and tells you on Home.",
                    autoUpdates,
                    appUpdates::setAutomatic
                )
                updateStatus?.takeIf { updateInfo == null || !it.startsWith("Update") }?.let { text ->
                    CardDivider()
                    Text(
                        text,
                        color = if (text.startsWith("Update downloaded")) PurpleAccent else TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
                CardDivider()
                ActionRow(
                    Icons.Outlined.Gavel,
                    "Disclaimer",
                    "Mangapill does not host any content. Everything is fetched from third-party sites.",
                    onClick = null
                )
            }
        }
    }

    when (confirm) {
        Confirm.HISTORY -> ConfirmDialog(
            title = "Clear reading history?",
            message = "Your progress for all ${history.size} titles will be forgotten. Saved titles stay in My List.",
            confirmLabel = "Clear",
            onConfirm = {
                confirm = null
                scope.launch { repository.clearHistory() }
            },
            onDismiss = { confirm = null }
        )
        Confirm.LIBRARY -> ConfirmDialog(
            title = "Clear My List?",
            message = "All ${library.size} saved titles will be removed. Your reading history is kept.",
            confirmLabel = "Clear",
            onConfirm = {
                confirm = null
                scope.launch { repository.clearLibrary() }
            },
            onDismiss = { confirm = null }
        )
        Confirm.DOWNLOADS -> ConfirmDialog(
            title = "Remove downloaded chapters?",
            message = "Every chapter saved for offline reading will be removed. Your library and history are kept.",
            confirmLabel = "Remove",
            onConfirm = {
                confirm = null
                downloads?.removeAll()
            },
            onDismiss = { confirm = null }
        )
        null -> Unit
    }
}

private enum class Confirm { HISTORY, LIBRARY, DOWNLOADS }

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

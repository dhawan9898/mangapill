package com.mangapill.app.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.mangapill.app.data.download.DownloadState
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.repository.unreadAhead
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextSecondary

/**
 * Asks, once per screen, to show the download notification (Android 13 and later). Downloads run
 * whatever the answer is.
 */
@Composable
fun rememberNotificationAsk(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return remember(context, launcher) {
        {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }
}

/**
 * "Download" on the series page: the next few unread chapters, every unread one, or all of them. Says
 * how many that is before starting, and turns into "Cancel" while this title has chapters waiting.
 */
@Composable
fun DownloadAllButton(
    repository: MangaRepository,
    sourceId: String,
    mangaId: String,
    shown: List<Chapter>,
    chapters: List<Chapter>,
    filtered: Boolean,
    readIds: Set<String>,
    /** The chapter the series is continued with: "Next 5" counts from here. */
    continueAt: Chapter?
) {
    val downloads = repository.downloads ?: return
    val states by downloads.states.collectAsState()
    val askNotifications = rememberNotificationAsk()
    var confirm by remember { mutableStateOf<List<Chapter>?>(null) }
    var menu by remember { mutableStateOf(false) }

    val keys = remember(chapters) { chapters.map { downloads.keyOf(sourceId, mangaId, it.id) } }
    val waiting = keys.filter { states[it] is DownloadState.Queued || states[it] is DownloadState.Running }
    fun missing(list: List<Chapter>) = list.filter {
        val state = states[downloads.keyOf(sourceId, mangaId, it.id)]
        state == null || state is DownloadState.Failed
    }
    val cancelling = waiting.isNotEmpty()
    val wanted = missing(shown)
    if (!cancelling && wanted.isEmpty()) return

    Box {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { if (cancelling) downloads.removeKeys(waiting) else menu = true }
                .minimumInteractiveComponentSize()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(if (cancelling) Icons.Default.Close else Icons.Default.Download, contentDescription = null, tint = PurpleAccent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                if (cancelling) "Cancel ${waiting.size}" else "Download",
                color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            // With a filter typed, every choice stays within what the filter shows.
            val visible = shown.mapTo(HashSet()) { it.id }
            val next = missing(unreadAhead(chapters, readIds, continueAt, NEXT_COUNT).filter { it.id in visible })
            val unread = missing(shown.filter { it.id !in readIds })
            listOf(
                "Next $NEXT_COUNT unread" to next,
                "All unread (${unread.size})" to unread,
                (if (filtered) "All shown (${wanted.size})" else "All chapters (${wanted.size})") to wanted
            ).forEach { (label, list) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    enabled = list.isNotEmpty(),
                    onClick = {
                        menu = false
                        confirm = list
                    }
                )
            }
        }
    }

    confirm?.let { list ->
        val saved = states.values.count { it is DownloadState.Done }
        val estimate = if (saved > 0) {
            " That is about ${formatSize(downloads.sizeBytes() / saved * list.size)}, going by your other downloads."
        } else ""
        ConfirmDialog(
            title = if (list.size == 1) "Download 1 chapter?" else "Download ${list.size} chapters?",
            message = "They are saved for reading offline.$estimate",
            confirmLabel = "Download",
            onConfirm = {
                confirm = null
                askNotifications()
                repository.downloadChapters(sourceId, mangaId, list, chapters)
            },
            onDismiss = { confirm = null },
            danger = false
        )
    }
}

private const val NEXT_COUNT = 5

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

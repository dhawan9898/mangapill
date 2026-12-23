package com.mangapill.app.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
 * "Download all" on the series page: says how many chapters that is before starting, and turns into
 * "Cancel" while this title has chapters waiting.
 */
@Composable
fun DownloadAllButton(
    repository: MangaRepository,
    sourceId: String,
    mangaId: String,
    shown: List<Chapter>,
    chapters: List<Chapter>,
    filtered: Boolean
) {
    val downloads = repository.downloads ?: return
    val states by downloads.states.collectAsState()
    val askNotifications = rememberNotificationAsk()
    var confirm by remember { mutableStateOf(false) }

    val keys = remember(chapters) { chapters.map { downloads.keyOf(sourceId, mangaId, it.id) } }
    val shownKeys = remember(shown) { shown.map { downloads.keyOf(sourceId, mangaId, it.id) } }
    val waiting = keys.filter { states[it] is DownloadState.Queued || states[it] is DownloadState.Running }
    val wanted = shown.filterIndexed { i, _ ->
        val state = states[shownKeys[i]]
        state == null || state is DownloadState.Failed
    }
    val cancelling = waiting.isNotEmpty()
    if (!cancelling && wanted.isEmpty()) return

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { if (cancelling) downloads.removeKeys(waiting) else confirm = true }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(if (cancelling) Icons.Default.Close else Icons.Default.Download, contentDescription = null, tint = PurpleAccent, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            when {
                cancelling -> "Cancel ${waiting.size}"
                filtered -> "Download ${wanted.size} shown"
                else -> "Download all"
            },
            color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
        )
    }

    if (confirm) {
        val saved = states.values.count { it is DownloadState.Done }
        val estimate = if (saved > 0) {
            " That is about ${formatSize(downloads.sizeBytes() / saved * wanted.size)}, going by your other downloads."
        } else ""
        ConfirmDialog(
            title = if (wanted.size == 1) "Download 1 chapter?" else "Download ${wanted.size} chapters?",
            message = "They are saved for reading offline.$estimate",
            confirmLabel = "Download",
            onConfirm = {
                confirm = false
                askNotifications()
                repository.downloadChapters(sourceId, mangaId, wanted, chapters)
            },
            onDismiss = { confirm = false },
            danger = false
        )
    }
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

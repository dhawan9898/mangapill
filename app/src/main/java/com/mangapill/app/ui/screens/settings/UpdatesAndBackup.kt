package com.mangapill.app.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.mangapill.app.data.backup.Backup
import com.mangapill.app.data.backup.BackupException
import com.mangapill.app.data.backup.RestoreResult
import com.mangapill.app.data.download.DownloadSettings
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.ui.components.ActionRow
import com.mangapill.app.ui.components.CardDivider
import com.mangapill.app.ui.components.ConfirmDialog
import com.mangapill.app.ui.components.SettingsCard
import com.mangapill.app.ui.components.ToggleRow
import com.mangapill.app.ui.screens.library.rememberNotificationRequest
import com.mangapill.app.ui.screens.reader.ReaderPrefs
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings → New chapters. */
@Composable
internal fun NewChapterSettings(repository: MangaRepository) {
    val prefs = repository.prefs
    val check by prefs.checkNewChapters.collectAsState()
    val notify by prefs.notifyNewChapters.collectAsState()
    val askForNotifications = rememberNotificationRequest()
    SettingsCard {
        ToggleRow(
            Icons.Outlined.Sync,
            "Check for new chapters",
            "About twice a day, for titles in My List marked Reading or Planned.",
            check,
            prefs::setCheckNewChapters
        )
        if (check) {
            CardDivider()
            ToggleRow(
                Icons.Outlined.NotificationsActive,
                "Notify me",
                if (notify && askForNotifications != null) "Android is blocking notifications. Tap to allow them." else "A notification when new chapters are found.",
                notify && askForNotifications == null
            ) { on ->
                prefs.setNotifyNewChapters(on)
                if (on) askForNotifications?.invoke()
            }
        }
    }
}

/** Settings → Backup: save the library to a file, or add a file's contents to it. */
@Composable
internal fun BackupSettings(repository: MangaRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backup = remember { Backup(AppDatabase.getInstance(context), repository.prefs, DownloadSettings.get(context), ReaderPrefs.get(context)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    /** A file that was read, and how many saved titles and history entries it holds. */
    var pending by remember { mutableStateOf<Pair<String, Pair<Int, Int>>?>(null) }
    var restored by remember { mutableStateOf<RestoreResult?>(null) }

    // A failure is shown here, in words; nothing of it may close the app.
    @Suppress("TooGenericExceptionCaught") // file providers fail in many ways
    fun run(failed: String, work: suspend () -> Unit) {
        busy = true
        message = null
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupException) {
                message = e.message
            } catch (e: Exception) {
                message = failed
                com.mangapill.app.data.ErrorReporter.report("backup", "$failed ${e.javaClass.simpleName}", e)
            } finally {
                busy = false
            }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) run("The backup could not be written.") {
            withContext(Dispatchers.IO) {
                val text = backup.export()
                // "wt": a file chosen again is replaced, not partly overwritten.
                val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No stream")
                out.use { it.write(text.toByteArray()) }
            }
            message = "Backup saved."
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) run("The file could not be read.") {
            pending = withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("No stream")
                val text = stream.use { readLimited(it) }
                text to backup.summary(text)
            }
        }
    }

    SettingsCard {
        ActionRow(
            Icons.Outlined.SaveAlt,
            "Back up to a file",
            "Library, reading history and settings. Passwords and sign-ins are left out.",
            onClick = if (busy) null else ({
                val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                runCatching { save.launch("mangapill-backup-$day.json") }.onFailure { message = "This phone has no file picker." }
                Unit
            })
        )
        CardDivider()
        ActionRow(
            Icons.Outlined.FileUpload,
            "Restore from a file",
            message ?: "Adds a backup to what is here. Nothing is removed.",
            onClick = if (busy) null else ({
                // Any type: file managers often do not know a .json file by its type.
                runCatching { open.launch(arrayOf("*/*")) }.onFailure { message = "This phone has no file picker." }
                Unit
            })
        )
    }

    pending?.let { (text, counts) ->
        val (saved, history) = counts
        ConfirmDialog(
            title = "Restore this backup?",
            message = "It holds $saved saved titles and $history titles in history. They are added to what is on this phone, and its settings are applied.",
            confirmLabel = "Restore",
            onConfirm = {
                pending = null
                run("The backup could not be restored.") {
                    // Seen through even when the screen goes: the library must not come back without its settings.
                    val result = withContext(NonCancellable + Dispatchers.IO) {
                        backup.restore(text).also {
                            repository.onLibraryChanged?.invoke()
                            repository.onHistoryChanged?.invoke()
                        }
                    }
                    restored = result
                    message = "Backup restored."
                }
            },
            onDismiss = { pending = null },
            danger = false
        )
    }
    restored?.takeIf { it.serversToAdd.isNotEmpty() }?.let { result ->
        ConfirmDialog(
            title = "Add your servers again",
            message = "Passwords and keys are not kept in backups. Add these under OPDS servers, with the same key as before, to get their history back: " +
                result.serversToAdd.joinToString(", "),
            confirmLabel = "OK",
            onConfirm = { restored = null },
            onDismiss = { restored = null },
            danger = false
        )
    }
}

private fun readLimited(stream: InputStream): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = stream.read(buffer)
        if (n < 0) return out.toString("UTF-8")
        out.write(buffer, 0, n)
        if (out.size() > Backup.MAX_BYTES) throw BackupException("This file is too large to be a Mangapill backup.")
    }
}

package com.mangapill.app.ui.screens.library

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.imports.ImportStatus
import com.mangapill.app.data.imports.LocalTitle
import com.mangapill.app.data.imports.UriImportSource
import com.mangapill.app.data.imports.LocalLibrary
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.MangaStatus
import com.mangapill.app.data.scraper.LocalScraper
import com.mangapill.app.ui.components.ConfirmDialog
import com.mangapill.app.ui.components.MangaCover
import com.mangapill.app.ui.components.SectionLabel
import com.mangapill.app.ui.components.StateMessage
import com.mangapill.app.ui.components.formatSize
import com.mangapill.app.ui.components.glass.liquidGlass
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary

/**
 * Opens the system file picker for several files at once and imports what is picked. Every file type
 * can be chosen: comic files are labelled all sorts of ways, and one that cannot be read says why.
 */
@Composable
internal fun rememberFileImport(local: LocalLibrary?, onPicked: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked: List<Uri> ->
        if (local == null || picked.isEmpty()) return@rememberLauncherForActivityResult
        val resolver = context.applicationContext.contentResolver
        local.import(picked.map { UriImportSource(resolver, it) })
        onPicked()
    }
    return {
        try {
            picker.launch(arrayOf("*/*"))
        } catch (e: ActivityNotFoundException) {
            com.mangapill.app.data.ErrorReporter.report("import", "No file picker", e)
            Toast.makeText(context, "This phone has no file picker", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
internal fun ImportButton(onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(Icons.Default.FileOpen, contentDescription = null, tint = PurpleAccent)
        Text("  Import files", color = PurpleAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** The running import, or what the last one did until it is dismissed. */
@Composable
internal fun ImportBanner(status: ImportStatus, onCancel: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    if (status.files == 0) return
    Column(
        modifier
            .fillMaxWidth()
            .liquidGlass(RoundedCornerShape(18.dp), 0.06f)
            .padding(start = 14.dp, top = 12.dp, end = 14.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (status.running) {
            Text("Importing ${status.index.coerceAtLeast(1)} of ${status.files}", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (status.current.isNotEmpty()) {
                Text(status.current, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val progress = status.progress
            val bar = Modifier.fillMaxWidth().height(4.dp)
            if (progress == null) {
                LinearProgressIndicator(bar, color = PurpleAccent)
            } else {
                LinearProgressIndicator(progress = { progress }, modifier = bar, color = PurpleAccent)
            }
        } else {
            Text(summary(status), color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        if (status.errors.isNotEmpty()) {
            Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                status.errors.forEach {
                    Column {
                        Text(it.file, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(it.reason, color = TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (status.running) {
                TextButton(onClick = onCancel, enabled = !status.cancelled) { Text(if (status.cancelled) "Stopping…" else "Cancel", color = TextSecondary) }
            } else {
                TextButton(onClick = onDismiss) { Text("OK", color = PurpleAccent) }
            }
        }
    }
}

private fun summary(status: ImportStatus): String {
    val parts = listOfNotNull(
        status.added.takeIf { it > 0 }?.let { "Imported ${books(it)}" },
        status.alreadyThere.takeIf { it > 0 }?.let { "${books(it)} already here" },
        status.errors.size.takeIf { it > 0 }?.let { if (it == 1) "1 file not imported" else "$it files not imported" },
        "Import cancelled".takeIf { status.cancelled }
    )
    return parts.joinToString(" · ").ifEmpty { "Nothing was imported" }
}

internal fun books(count: Int): String = if (count == 1) "1 book" else "$count books"

private fun LocalTitle.asManga() = Manga(
    id = seriesId, title = name, slug = seriesId, coverImage = Uri.fromFile(cover).toString(),
    status = MangaStatus.UNKNOWN, sourceId = LocalScraper.ID
)

/** The imported titles at the top of the "On device" list. */
internal fun LazyListScope.importedFiles(
    titles: List<LocalTitle>,
    onOpen: (Manga) -> Unit,
    onDelete: (LocalTitle) -> Unit,
    onImport: () -> Unit
) {
    item(key = "imported-label") { SectionLabel("Imported files") }
    if (titles.isEmpty()) {
        item(key = "imported-empty") {
            StateMessage(
                icon = Icons.Default.FileOpen,
                title = "Read your own comics",
                message = "Import CBZ or ZIP files to read them without a connection. Books of one series are grouped together.",
                actionLabel = "Choose files",
                onAction = onImport,
                actionIcon = null
            )
        }
    }
    items(titles, key = { "imported:" + it.seriesId }) { title ->
        val manga = title.asManga()
        Row(
            Modifier
                .fillMaxWidth()
                .liquidGlass(RoundedCornerShape(18.dp), 0.06f)
                .clickable { onOpen(manga) }
                .padding(start = 10.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.width(56.dp).height(82.dp).clip(RoundedCornerShape(10.dp))) {
                MangaCover(manga, Modifier.fillMaxWidth().height(82.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title.name, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${books(title.books.size)} · ${formatSize(title.bytes)}", color = TextSecondary, fontSize = 12.sp)
            }
            IconButton(onClick = { onDelete(title) }) {
                Icon(Icons.Default.Delete, contentDescription = "Delete ${title.name}", tint = TextMuted)
            }
        }
    }
}

internal const val DELETE_FAILED = "Could not delete it completely. Free some space and try again."

@Composable
internal fun DeleteTitleDialog(name: String, count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = "Delete $name?",
        message = "${books(count)} and your reading progress are removed from this phone. The files you imported them from stay where they are.",
        confirmLabel = "Delete",
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}

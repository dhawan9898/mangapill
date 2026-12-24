package com.mangapill.app.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.mangapill.app.data.model.BookmarkStatus
import com.mangapill.app.data.repository.LibraryEntry
import com.mangapill.app.ui.components.PillButton
import com.mangapill.app.ui.components.glass.liquidGlass
import com.mangapill.app.ui.theme.BorderSubtle
import com.mangapill.app.ui.theme.GlassDark
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.SelectBorder
import com.mangapill.app.ui.theme.SelectFill
import com.mangapill.app.ui.theme.Surface
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary

/** "All · Reading · Planned · Completed · Dropped" above My List. */
@Composable
internal fun CategoryChips(library: List<LibraryEntry>, selected: BookmarkStatus?, onSelect: (BookmarkStatus?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        (listOf<BookmarkStatus?>(null) + BookmarkStatus.entries).forEach { status ->
            val count = if (status == null) library.size else library.count { it.status == status }
            val on = status == selected
            Text(
                "${status?.label ?: "All"} $count",
                color = if (on) TextPrimary else TextSecondary,
                fontSize = 12.sp,
                fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (on) SelectFill else GlassDark.copy(alpha = 0.2f))
                    .border(1.dp, if (on) SelectBorder else BorderSubtle, CircleShape)
                    .selectable(selected = on, role = Role.Tab) { onSelect(status) }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

/** What holding a cover in My List offers: another category, or removing it. */
@Composable
internal fun CategoryDialog(entry: LibraryEntry, onMove: (BookmarkStatus) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                // Solid under the glass: the covers behind must not show through the choices.
                .background(Surface, RoundedCornerShape(22.dp))
                .liquidGlass(RoundedCornerShape(22.dp), 0.06f, base = GlassDark)
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                entry.manga.title,
                color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 8.dp)
            )
            BookmarkStatus.entries.forEach { status ->
                val on = status == entry.status
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .selectable(selected = on, role = Role.RadioButton) { onMove(status) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(status.label, color = if (on) TextPrimary else TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (on) Icon(Icons.Default.Check, contentDescription = null, tint = PurpleAccent)
                }
            }
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("Cancel", onDismiss, Modifier.weight(1f))
                PillButton("Remove", onRemove, Modifier.weight(1f))
            }
        }
    }
}

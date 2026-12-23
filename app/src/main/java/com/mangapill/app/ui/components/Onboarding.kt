package com.mangapill.app.ui.components

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.data.model.Genres
import com.mangapill.app.ui.components.glass.GlassChip
import com.mangapill.app.ui.components.glass.PrimaryButton
import com.mangapill.app.ui.theme.OledSurface
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary

private const val MAX_PICKS = 5

/**
 * First launch: "What do you like to read?" The picked genres lead Home until the reading history
 * takes over. Same question as AniStream and CineStream; skippable, asked once.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GenreOnboardingSheet(onDone: (List<String>) -> Unit) {
    val picked = remember { mutableStateListOf<String>() }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { onDone(emptyList()) }, sheetState = sheet, containerColor = OledSurface) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Welcome to MangaPill", color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(6.dp))
            Text("Pick up to $MAX_PICKS genres you like, and Home starts with them. Your picks stay on this device.", color = TextSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(16.dp))
            // The genres scroll so Skip and Continue stay on screen.
            androidx.compose.foundation.layout.Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Genres.all.forEach { g ->
                        val on = g.slug in picked
                        GlassChip(
                            label = g.name,
                            selected = on,
                            leading = if (on) Icons.Default.Check else null,
                            onClick = { if (on) picked.remove(g.slug) else if (picked.size < MAX_PICKS) picked.add(g.slug) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("Skip", { onDone(emptyList()) })
                PrimaryButton(onClick = { onDone(picked.toList()) }, enabled = picked.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Text(if (picked.isEmpty()) "Pick a genre" else "Continue with ${picked.size}", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

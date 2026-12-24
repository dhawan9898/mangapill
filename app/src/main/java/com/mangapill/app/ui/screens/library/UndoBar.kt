package com.mangapill.app.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.ui.navigation.bottomContentPadding
import com.mangapill.app.ui.theme.PurpleAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A removal that waits a few seconds so it can be taken back. Nothing is deleted until [commit], so
 * "Undo" loses nothing, whatever the row holds.
 */
class PendingRemovals {
    class Removal(val id: String, val message: String, val run: suspend () -> Unit)

    var current by mutableStateOf<Removal?>(null)
        private set

    // Not the screen's scope: leaving the screen must not drop a removal already chosen.
    private val scope = com.mangapill.app.data.appScope("library-remove", Dispatchers.Main.immediate)

    /** Hides [id] now; the one removed before it can no longer be undone. */
    fun remove(id: String, message: String, run: suspend () -> Unit) {
        commit()
        current = Removal(id, message, run)
    }

    fun undo() {
        current = null
    }

    fun commit() {
        val removal = current ?: return
        scope.launch {
            removal.run()
            // Cleared only now, so the row does not flash back while it is being removed.
            if (current === removal) current = null
        }
    }
}

@Composable
fun UndoBar(pending: PendingRemovals, modifier: Modifier = Modifier) {
    val removal = pending.current ?: return
    LaunchedEffect(removal) {
        delay(UNDO_MS)
        pending.commit()
    }
    Row(
        modifier
            .padding(start = 16.dp, end = 16.dp, bottom = bottomContentPadding())
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.inverseSurface)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            removal.message,
            color = MaterialTheme.colorScheme.inverseOnSurface,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = pending::undo) { Text("Undo", color = PurpleAccent) }
    }
}

private const val UNDO_MS = 5_000L

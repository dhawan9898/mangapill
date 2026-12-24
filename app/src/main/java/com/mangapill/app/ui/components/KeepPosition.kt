package com.mangapill.app.ui.components

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first

/**
 * Goes back to the position [state] was restored with once its rows are [ready]. A list shown before
 * its rows have loaded forgets a position past its end. Does nothing once the reader has scrolled.
 */
@Composable
fun KeepPosition(state: LazyListState, ready: Boolean) {
    val index = remember(state) { state.firstVisibleItemIndex }
    val offset = remember(state) { state.firstVisibleItemScrollOffset }
    var touched by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        state.interactionSource.interactions.first { it is DragInteraction.Start }
        touched = true
    }
    LaunchedEffect(state, ready) {
        if (ready && !touched && state.firstVisibleItemIndex < index) state.scrollToItem(index, offset)
    }
}

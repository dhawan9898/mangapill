package com.mangapill.app.ui.screens.reader

import android.view.KeyEvent

/**
 * The volume keys turn pages while a reader that asked for them is on screen. The activity passes its
 * key events here (Compose only sees keys on the focused element).
 */
object ReaderKeys {
    /** Set by the open reader: true turns forward. Null leaves the keys to the volume. */
    var onPageKey: ((forward: Boolean) -> Unit)? = null

    /** True when the key was used for the reader (both its press and its release are swallowed). */
    fun handle(event: KeyEvent): Boolean {
        val turn = onPageKey ?: return false
        val forward = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> true
            KeyEvent.KEYCODE_VOLUME_UP -> false
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) turn(forward)
        return true
    }
}

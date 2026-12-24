package com.mangapill.app.data.sync

import android.content.SharedPreferences
import com.mangapill.app.data.SecretBox

/**
 * Preferences where the entries in [secret] (sign-in tokens) are encrypted with [SecretBox]. An entry
 * an older version left in clear text is encrypted the first time the store is opened.
 *
 * On the rare phone whose keystore does not work the entry stays readable in the app's private
 * storage, as it was before: refusing to keep it would sign the reader out at every start.
 */
class SealedStore(
    private val sp: SharedPreferences,
    private val secret: Set<String>,
    private val seal: (String) -> String = SecretBox::seal,
    private val open: (String) -> String = SecretBox::open
) : KeyValueStore {
    init {
        for (key in secret) {
            val stored = sp.getString(key, null) ?: continue
            if (!SecretBox.isSealed(stored)) set(key, stored)
        }
    }

    override fun get(key: String): String? {
        val stored = sp.getString(key, null) ?: return null
        return if (key in secret) open(stored).ifEmpty { null } else stored
    }

    override fun set(key: String, value: String?) {
        val stored = if (value != null && key in secret) seal(value).ifEmpty { value } else value
        sp.edit().apply { if (stored == null) remove(key) else putString(key, stored) }.apply()
    }
}

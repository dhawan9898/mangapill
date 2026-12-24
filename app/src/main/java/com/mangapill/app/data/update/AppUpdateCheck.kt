package com.mangapill.app.data.update

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject

/**
 * Looks for a newer release by itself, once a day, when the app comes to the front. What it finds is
 * kept, so the notice is still there after a restart, and goes away once that version is installed.
 * Failures are silent: Settings → Check for updates says what is wrong.
 */
class AppUpdateCheck(
    context: Context,
    private val currentVersion: String,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetch: suspend (current: String) -> UpdateInfo? = { AppUpdateService.checkForUpdate(currentVersion = it) }
) {
    private val sp = context.getSharedPreferences("mangapill_app_update", Context.MODE_PRIVATE)
    private val running = Mutex()

    private val _available = MutableStateFlow(stored())
    /** A release newer than the installed app, or null. */
    val available: StateFlow<UpdateInfo?> = _available

    private val _automatic = MutableStateFlow(sp.getBoolean(KEY_AUTOMATIC, true))
    val automatic: StateFlow<Boolean> = _automatic

    private val _dismissed = MutableStateFlow(sp.getString(KEY_DISMISSED, null))
    /** The version the reader said "Later" to: no notice for it, though Settings still offers it. */
    val dismissed: StateFlow<String?> = _dismissed

    fun setAutomatic(on: Boolean) {
        _automatic.value = on
        sp.edit().putBoolean(KEY_AUTOMATIC, on).apply()
    }

    fun dismiss(version: String) {
        _dismissed.value = version
        sp.edit().putString(KEY_DISMISSED, version).apply()
    }

    /** Asks GitHub if the last answer is a day old, or the last try failed over an hour ago. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    suspend fun checkIfDue() {
        if (!_automatic.value || !due(KEY_CHECKED, DAY_MS) || !due(KEY_TRIED, HOUR_MS)) return
        if (!running.tryLock()) return
        try {
            sp.edit().putLong(KEY_TRIED, now()).apply()
            record(fetch(currentVersion))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline or GitHub is busy: tried again later.
        } finally {
            running.unlock()
        }
    }

    /** The answer of a check, this class's own or the one made by hand in Settings. */
    fun record(info: UpdateInfo?) {
        _available.value = info
        val json = info?.let {
            JSONObject().put("version", it.version).put("notes", it.releaseNotes).put("url", it.apkUrl)
                .put("size", it.size ?: -1L).put("published", it.publishedAt.orEmpty()).toString()
        }
        sp.edit().putString(KEY_FOUND, json).putLong(KEY_CHECKED, now()).apply()
    }

    /** A clock set back counts as due, or a check stamped in the future would never come round. */
    private fun due(key: String, every: Long): Boolean {
        val since = now() - sp.getLong(key, 0L)
        return since >= every || since < 0
    }

    private fun stored(): UpdateInfo? = runCatching {
        val o = JSONObject(sp.getString(KEY_FOUND, null) ?: return null)
        UpdateInfo(
            version = o.getString("version"),
            releaseNotes = o.optString("notes"),
            apkUrl = o.getString("url"),
            size = o.optLong("size", -1L).takeIf { it > 0 },
            publishedAt = o.optString("published").ifEmpty { null }
        ).takeIf { AppUpdateService.isNewerVersion(it.version, currentVersion) }
    }.getOrNull()

    private companion object {
        const val KEY_FOUND = "found"
        const val KEY_CHECKED = "checked_at"
        const val KEY_TRIED = "tried_at"
        const val KEY_AUTOMATIC = "automatic"
        const val KEY_DISMISSED = "dismissed"
        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 24 * HOUR_MS
    }
}

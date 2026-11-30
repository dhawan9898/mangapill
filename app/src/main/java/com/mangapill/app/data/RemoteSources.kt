package com.mangapill.app.data

import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.scraper.BaseScraper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * Remote kill switch: sources-config.json in the repository ({ "disabledSources": ["id", ...] }) lists
 * sources that broke, so every installed app skips them at once, without a release. Read at most every
 * few hours; the last good copy is kept. Never throws.
 */
object RemoteSources {
    private const val URL = "https://raw.githubusercontent.com/dhawan9898/mangapill/main/sources-config.json"
    private const val REFRESH_MS = 6L * 3600 * 1000

    /** Source ids only (letters, digits, - and _), at most 50. */
    fun parse(json: String): Set<String>? = runCatching {
        val arr = JSONObject(json).optJSONArray("disabledSources") ?: return@runCatching emptySet<String>()
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.matches(Regex("^[A-Za-z0-9_-]{1,40}$")) } }.take(50).toSet()
    }.getOrNull()

    suspend fun refresh(prefs: AppPrefs) {
        if (System.currentTimeMillis() - prefs.remoteConfigFetchedAt < REFRESH_MS) return
        withContext(Dispatchers.IO) {
            runCatching {
                BaseScraper.sharedClient.newCall(Request.Builder().url(URL).header("Cache-Control", "no-cache").build()).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    parse(res.body?.string().orEmpty())?.let(prefs::setRemoteDisabledSources)
                }
            }
        }
    }
}

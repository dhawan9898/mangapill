package com.mangapill.app.data.repository

import kotlin.math.max
import kotlin.math.pow

/**
 * What the reading history says about taste, for "Because you read" and the order of Home's genre
 * rails. Same idea as the web apps (streamkit/core/recommend.ts): how far the reader got, times a
 * 30-day half-life, so a series read for dozens of chapters last week steers more than one opened
 * once months ago. Everything stays on the device.
 */
object Taste {
    private const val DAY_MS = 24.0 * 3600 * 1000

    /** How much one history entry should steer suggestions. */
    fun readWeight(chapterNumber: Float, lastReadAt: Long, now: Long = System.currentTimeMillis()): Double {
        val chapter = if (chapterNumber.isFinite()) chapterNumber else 0f
        // Chapter reached, not chapters read (a reader may start mid-series), but a good proxy.
        val engagement = when {
            chapter >= 10f -> 1.6
            chapter >= 3f -> 1.2
            chapter >= 1.5f -> 0.8
            else -> 0.4
        }
        val ageDays = max(0.0, (now - lastReadAt) / DAY_MS)
        return engagement * 0.5.pow(ageDays / 30.0)
    }

    /** Genre slugs ranked by weighted history (each genre once per title). */
    fun genreAffinity(entries: List<Pair<List<String>, Double>>, limit: Int = 3): List<String> {
        val score = LinkedHashMap<String, Double>()
        for ((genres, weight) in entries) {
            if (!weight.isFinite() || weight <= 0.0) continue
            for (g in genres.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) score[g] = (score[g] ?: 0.0) + weight
        }
        return score.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    /**
     * New chapters of a series the reader follows (same rule as AniStream's new episodes): the app
     * remembers the newest chapter it saw; when the reader had caught up with it and the series now
     * has more, those are new. The first sighting only records. Returns (new count, mark to keep).
     */
    fun newChapters(readUpTo: Float, latest: Float, previous: Float?): Pair<Int, Float> {
        if (!latest.isFinite() || latest <= 0f) return 0 to (previous ?: 0f)
        val read = if (readUpTo.isFinite()) readUpTo else 0f
        if (previous == null) return 0 to latest
        // Read up to the newest: nothing new, and this is the new mark.
        if (read >= latest) return 0 to latest
        if (read >= previous && latest > previous) {
            // Whole chapters only: 101.5 after 101 is one new release, not half of one.
            val count = kotlin.math.ceil((latest - maxOf(read, previous)).toDouble()).toInt().coerceAtLeast(1)
            return count to previous
        }
        return 0 to latest
    }
}

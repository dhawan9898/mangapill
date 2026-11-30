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
}

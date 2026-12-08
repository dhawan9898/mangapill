package com.mangapill.app.data.repository

import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga

/** Lower-case letters and digits only, so "Solo Leveling!" and "solo-leveling" compare equal. */
internal fun normalizeTitle(title: String): String = title.lowercase().filter { it.isLetterOrDigit() }

/**
 * Round-robin merge of the lists several sources returned, so every source is represented near the
 * top, dropping titles another source already provided (compared by [normalizeTitle]).
 *
 * Entries with the same [Manga.key] are always dropped, a single source included: the key is the
 * item key of the lazy grids and rows that show these lists, and a repeated key closes the app.
 * One source may list two different titles with the same name, so within a source only the key counts.
 */
internal fun interleaveSources(lists: List<List<Manga>>): List<Manga> {
    if (lists.size == 1) return lists[0].distinctBy { it.key }
    val out = ArrayList<Manga>()
    val keys = HashSet<String>()
    val titles = HashSet<String>()
    var i = 0
    while (lists.any { i < it.size }) {
        for (list in lists) {
            val m = list.getOrNull(i) ?: continue
            if (m.key in keys) continue
            // A title with no letters or digits ("!!!") has an empty name to compare: keep it.
            val name = normalizeTitle(m.title)
            if (name.isNotEmpty() && !titles.add(name)) continue
            keys += m.key
            out.add(m)
        }
        i++
    }
    return out
}

/** A chapter list without repeated ids (they are the item keys of the chapter list on screen). */
internal fun uniqueChapters(chapters: List<Chapter>): List<Chapter> = chapters.distinctBy { it.id }

/**
 * One entry per series: of the entries that share a [Manga.key], or a title ([normalizeTitle]; the
 * same series saved from two sources), the one with the highest [stamp] (most recently updated)
 * survives. Order is kept. A title with no letters or digits has no name to compare and is only
 * matched by key.
 */
internal fun <T> dedupeSeries(items: List<T>, manga: (T) -> Manga, stamp: (T) -> Long): List<T> {
    val best = HashMap<String, T>()
    val ids = ArrayList<String>(items.size)
    for (item in items) {
        val m = manga(item)
        val name = normalizeTitle(m.title)
        val id = if (name.isNotEmpty()) "t:$name" else "k:${m.key}"
        ids += id
        val current = best[id]
        if (current == null || stamp(item) > stamp(current)) best[id] = item
    }
    val emitted = HashSet<String>()
    val out = ArrayList<T>(best.size)
    for ((i, item) in items.withIndex()) {
        // The winner keeps its own position in the list.
        if (best[ids[i]] === item && emitted.add(ids[i])) out.add(item)
    }
    return out
}

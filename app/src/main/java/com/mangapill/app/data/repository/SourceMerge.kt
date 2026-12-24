package com.mangapill.app.data.repository

import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.scraper.LocalScraper

private val BRACKETS = Regex("[(\\[{]([^)\\]}]*)[)\\]}]")
private val LABELS = setOf(
    "official", "official translation", "official english", "english", "en", "eng",
    "manga", "manhwa", "manhua", "webtoon", "webcomic", "comic", "web comic"
)

/** Lower-case letters and digits only, so "Solo Leveling!" and "solo-leveling" compare equal. */
internal fun normalizeTitle(title: String): String {
    // "Solo Leveling (Official)" and "Solo Leveling [Manhwa]" are the same series as "Solo Leveling";
    // "One Piece (Official Colored)" is an edition of its own, so only known labels are dropped.
    val bare = title.replace(BRACKETS) { if (it.groupValues[1].trim().lowercase() in LABELS) " " else it.value }
    val name = bare.lowercase().filter { it.isLetterOrDigit() }
    return name.ifEmpty { title.lowercase().filter { it.isLetterOrDigit() } }
}

/**
 * Round-robin merge of the lists several sources returned, so every source is represented near the
 * top, dropping titles another source already provided (compared by [normalizeTitle]).
 *
 * Entries with the same [Manga.key] are always dropped, a single source included: the key is the
 * item key of the lazy grids and rows that show these lists, and a repeated key closes the app.
 * The same title twice in one source is dropped too: it shows as a duplicate card (and used to
 * vanish only once a second source answered, making the list jump).
 */
internal fun interleaveSources(lists: List<List<Manga>>): List<Manga> {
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

/**
 * [shown] followed by what [further] pages add to it. What is on screen keeps its place; a title
 * already there, by key or name, is not added again.
 */
internal fun appendResults(shown: List<Manga>, further: List<List<Manga>>): List<Manga> {
    val keys = shown.mapTo(HashSet()) { it.key }
    val titles = shown.mapTo(HashSet()) { normalizeTitle(it.title) }
    return shown + interleaveSources(further).filter {
        val name = normalizeTitle(it.title)
        keys.add(it.key) && (name.isEmpty() || titles.add(name))
    }
}

/** A chapter list without repeated ids (they are the item keys of the chapter list on screen). */
internal fun uniqueChapters(chapters: List<Chapter>): List<Chapter> = chapters.distinctBy { it.id }

/**
 * One entry per series: of the entries that share a [Manga.key], or a title ([normalizeTitle]; the
 * same series saved from two sources), the one with the highest [stamp] (most recently updated)
 * survives. Order is kept. A title with no letters or digits has no name to compare and is only
 * matched by key, and so is an imported one: the reader's files are not a copy of a website's title.
 */
internal fun <T> dedupeSeries(items: List<T>, manga: (T) -> Manga, stamp: (T) -> Long): List<T> {
    val best = HashMap<String, T>()
    val ids = ArrayList<String>(items.size)
    for (item in items) {
        val m = manga(item)
        val name = normalizeTitle(m.title)
        val id = if (name.isNotEmpty() && m.sourceId != LocalScraper.ID) "t:$name" else "k:${m.key}"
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

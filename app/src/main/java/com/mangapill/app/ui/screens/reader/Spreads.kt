package com.mangapill.app.ui.screens.reader

/**
 * The pages (by index, from 0) shown together when two go side by side. A page wider than it is tall
 * ([wide]) is already a spread and stands alone, as does the first page with [coverAlone].
 */
internal fun spreads(count: Int, wide: Set<Int>, coverAlone: Boolean): List<IntRange> {
    val out = ArrayList<IntRange>(count)
    var i = 0
    while (i < count) {
        val alone = (coverAlone && i == 0) || i in wide || i + 1 >= count || i + 1 in wide
        val last = if (alone) i else i + 1
        out.add(i..last)
        i = last + 1
    }
    return out
}

/** Which of [spreads] holds page index [page]; the nearest end for one outside the chapter. */
internal fun spreadOf(spreads: List<IntRange>, page: Int): Int {
    val found = spreads.indexOfFirst { page <= it.last }
    return if (found >= 0) found else spreads.lastIndex.coerceAtLeast(0)
}

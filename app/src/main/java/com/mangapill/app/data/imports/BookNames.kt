package com.mangapill.app.data.imports

/** What a comic file's name says about it: the series, and which volume or chapter of it this is. */
internal data class BookName(val series: String, val volume: Float?, val chapter: Float?, val name: String)

/**
 * Reads names such as "Series v02.cbz", "Series - 015.zip" or "[Group] Series Ch. 10.5 (Digital).cbz".
 * Files whose names give the same series end up as one title.
 */
internal object BookNames {

    /** The series of a file named only by its number ("001.cbz"). */
    const val UNTITLED = "Imported comics"

    private val EXTENSION = Regex("""\.(cbz|zip|cbr|rar|pdf|7z)$""", RegexOption.IGNORE_CASE)
    private val TAGS = Regex("""\[[^\[\]]*]|\([^()]*\)|\{[^{}]*\}""")
    /** A dot that separates words, not the one in "10.5". */
    private val WORD_DOT = Regex("""(?<!\d)\.|\.(?!\d)""")
    // Not after a letter or digit: in "c010v2" the "v2" is a second version of the scan, not a volume.
    private val VOLUME = Regex("""(?<![\p{L}\p{N}])(?:volume|vol|v)[ ]*(\d{1,4}(?:\.\d+)?)(?!\d)""", RegexOption.IGNORE_CASE)
    private val CHAPTER = Regex("""(?:(?<!\p{L})(?:chapter|chap|ch|c|episode|ep)[ ]*|#[ ]*)(\d{1,5}(?:\.\d+)?)(?!\d)""", RegexOption.IGNORE_CASE)
    /** "Series 01 - Subtitle". */
    private val BEFORE_SUBTITLE = Regex("""(?<=\s)(\d{1,4}(?:\.\d+)?)(?=\s+[-–—]\s+\S)""")
    private val AT_END = Regex("""(?<![\p{L}\p{N}.])(\d{1,4}(?:\.\d+)?)\s*$""")
    private val PART_OF_NAME = Regex("""(?<!\p{L})no\s*$""", RegexOption.IGNORE_CASE)
    private const val EDGES = " -–—_#,:;+~."
    private val YEARS = 1900f..2099f

    fun parse(fileName: String): BookName {
        val name = fileName.substringAfterLast('/').replace(EXTENSION, "").trim()
        val text = name.replace('_', ' ').replace(WORD_DOT, " ").replace(TAGS, " ").replace(Regex("\\s+"), " ").trim()
        var volume = VOLUME.find(text)
        var chapter = CHAPTER.find(text)
        if (volume == null && chapter == null) chapter = bareNumber(text)
        val cut = listOfNotNull(volume?.range?.first, chapter?.range?.first).minOrNull() ?: text.length
        val series = text.substring(0, cut).trim { it in EDGES }
        return BookName(
            series.ifEmpty { UNTITLED },
            volume?.groupValues?.get(1)?.toFloatOrNull(),
            chapter?.groupValues?.get(1)?.toFloatOrNull(),
            name.ifEmpty { fileName }
        )
    }

    /** A number with no "v" or "ch" before it counts as the chapter, unless it reads as part of the title. */
    private fun bareNumber(text: String): MatchResult? {
        val found = BEFORE_SUBTITLE.find(text) ?: AT_END.find(text) ?: return null
        val before = text.substring(0, found.range.first)
        val number = found.groupValues[1]
        // "Kaiju No 8" and "Cyberpunk 2077".
        if (PART_OF_NAME.containsMatchIn(before)) return null
        if (before.isNotBlank() && number.length == 4 && number.toFloat() in YEARS) return null
        return found
    }
}

/** "page2" before "page10": runs of digits compare as numbers, the rest without regard to case. */
internal val naturalOrder: Comparator<String> = Comparator { a, b ->
    var i = 0
    var j = 0
    var result = 0
    while (result == 0 && i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            val endA = digitsEnd(a, i)
            val endB = digitsEnd(b, j)
            val x = a.substring(i, endA).trimStart('0')
            val y = b.substring(j, endB).trimStart('0')
            result = if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
            i = endA
            j = endB
        } else {
            result = a[i++].lowercaseChar().compareTo(b[j++].lowercaseChar())
        }
    }
    if (result == 0) result = (a.length - i).compareTo(b.length - j)
    if (result == 0) a.compareTo(b) else result
}

private fun digitsEnd(text: String, from: Int): Int {
    var end = from
    while (end < text.length && text[end].isDigit()) end++
    return end
}

/** [naturalOrder] folder by folder, for names inside an archive. */
internal val pathOrder: Comparator<String> = Comparator { a, b ->
    val x = a.split('/', '\\')
    val y = b.split('/', '\\')
    var result = 0
    var i = 0
    while (result == 0 && i < minOf(x.size, y.size)) {
        result = naturalOrder.compare(x[i], y[i])
        i++
    }
    if (result == 0) x.size.compareTo(y.size) else result
}

package com.mangapill.app.data.imports

import org.junit.Assert.assertEquals
import org.junit.Test

class BookNamesTest {
    private fun parsed(file: String) = BookNames.parse(file).let { Triple(it.series, it.volume, it.chapter) }

    @Test fun volumesAndChaptersAreTakenOffTheSeriesName() {
        assertEquals(Triple("Series", 2f, null), parsed("Series v02.cbz"))
        assertEquals(Triple("Series", 12f, null), parsed("Series Vol. 12 (2019) (Digital).zip"))
        assertEquals(Triple("Series", null, 10.5f), parsed("[Group] Series Ch. 10.5 [EN].cbz"))
        assertEquals(Triple("Series", 1f, 3f), parsed("Series v01c003.cbz"))
        assertEquals(Triple("My Series", null, 7f), parsed("My_Series_c007v2.CBZ"))
        assertEquals(Triple("Dr Stone", null, 4f), parsed("Dr.Stone.004.cbz"))
        assertEquals(Triple("Series", null, 15f), parsed("Series - 015.cbz"))
        assertEquals(Triple("Series", null, 3f), parsed("Series #3.zip"))
        assertEquals(Triple("Series", null, 1f), parsed("Series - 01 - The beginning.cbz"))
        assertEquals(Triple("Mob Psycho 100", 3f, null), parsed("Mob Psycho 100 v03.cbz"))
    }

    @Test fun numbersThatBelongToTheNameStayInIt() {
        assertEquals(Triple("Kaiju No 8", null, null), parsed("Kaiju No. 8.cbz"))
        assertEquals(Triple("Cyberpunk 2077", null, null), parsed("Cyberpunk 2077.cbz"))
        assertEquals(Triple("A Quiet Story", null, null), parsed("A Quiet Story.zip"))
        assertEquals(Triple("20th Century Boys", 1f, null), parsed("20th Century Boys v01.cbz"))
    }

    @Test fun aFileNamedOnlyByItsNumberGoesWithTheOtherSuchFiles() {
        assertEquals(Triple(BookNames.UNTITLED, null, 1f), parsed("001.cbz"))
        assertEquals(Triple(BookNames.UNTITLED, 2f, null), parsed("Vol 2.cbz"))
    }

    @Test fun numbersSortByValue() {
        val names = listOf("p10.png", "P2.png", "p1.png", "p002b.png", "cover.png", "1.png")
        assertEquals(listOf("1.png", "cover.png", "p1.png", "P2.png", "p002b.png", "p10.png"), names.sortedWith(naturalOrder))
        val paths = listOf("ch10/1.jpg", "ch2/10.jpg", "ch2/9.jpg", "ch2.5/1.jpg")
        assertEquals(listOf("ch2/9.jpg", "ch2/10.jpg", "ch2.5/1.jpg", "ch10/1.jpg"), paths.sortedWith(pathOrder))
    }

    @Test fun onlyPicturesThatAreNotHiddenFilesArePages() {
        listOf("a.jpg", "dir/b.JPEG", "c.png", "d.webp", "e.gif", "f.avif").forEach { assertEquals(it, true, ComicArchive.isPage(it)) }
        listOf("__MACOSX/a.jpg", "__macosx\\a.jpg", ".a.jpg", "dir/._a.jpg", ".git/a.png", "../../a.png", "a.txt", "a.svg", "a", "b.zip")
            .forEach { assertEquals(it, false, ComicArchive.isPage(it)) }
    }
}

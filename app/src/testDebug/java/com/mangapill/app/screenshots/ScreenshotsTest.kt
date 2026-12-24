package com.mangapill.app.screenshots

import android.graphics.*
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.first
import com.mangapill.app.MainActivity
import com.mangapill.app.MangapillApp
import com.mangapill.app.data.local.*
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

const val PHONE = "w393dp-h851dp-port-xhdpi"

/**
 * Renders the real app screens with seeded data into app/build/screenshots, for before/after checks
 * of UI changes. It asserts nothing and takes minutes, so it only runs with SCREENSHOTS=1. A step
 * that cannot find its button prints "STEP ... failed" and the tour carries on.
 */
@OptIn(ExperimentalRoborazziApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = PHONE)
class ScreenshotsTest {
    @get:Rule val rule = createEmptyComposeRule()
    val app: MangapillApp get() = ApplicationProvider.getApplicationContext()

    @Before fun onlyOnRequest() = assumeTrue("Set SCREENSHOTS=1 to render screens", System.getenv("SCREENSHOTS") == "1")

    fun art(f: File, w: Int, h: Int, hue: Float, label: String) {
        f.parentFile!!.mkdirs()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.HSVToColor(floatArrayOf(hue, .65f, .85f)), Color.HSVToColor(floatArrayOf((hue + 60) % 360, .8f, .3f)), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p); p.shader = null
        p.color = Color.WHITE; p.textSize = w / 9f; c.drawText(label, w * .08f, h * .2f, p)
        p.alpha = 70; c.drawCircle(w * .7f, h * .55f, w * .28f, p)
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    val titles = listOf("Lantern Keeper", "The Glass Orchard of the Forgotten Queen Returns", "Iron Tide", "Paper Moon Cafe", "Zero Gravity Chef", "Ashen Road", "Little Witch Census", "Night Ferry", "Blue Signal", "Stone Garden", "Afterschool Orbit", "Red Thread")

    fun seed(history: Boolean = true, onboarded: Boolean = true) = runBlocking {
        val prefs = app.repository.prefs
        if (onboarded) prefs.markOnboardingDone()
        val db = AppDatabase.getInstance(app)
        val now = System.currentTimeMillis()
        titles.forEachIndexed { i, t ->
            val cover = File(app.filesDir, "art/c$i.png"); art(cover, 300, 450, i * 31f % 360, t.take(12))
            db.mangaDao().insertManga(MangaEntity("mangapill:$i", t, "s$i", "file://${cover.path}", "A quiet courier inherits a map that redraws itself every night, and must deliver it before the city forgets its own streets. ".repeat(2), if (i % 3 == 0) "COMPLETED" else "ONGOING", 6.8f + i * 0.2f, "Action,Fantasy,Adventure", "mangapill", 30f, now - i * 1000))
        }
        val dl = app.repository.downloads!!
        val chapters = (30 downTo 1).map { Chapter("ch$it", "0", it.toFloat(), "Chapter $it", "2026-12-0${it % 9 + 1}", "") }
        val dir = File(app.filesDir, "downloads/" + dl.keyOf("mangapill", "0", "ch12"))
        for (p in 1..8) art(File(dir, "%04d".format(p)), 800, 1200, p * 40f % 360, "Page $p")
        File(dir, "pages").writeText("8")
        File(dir.parentFile, "chapters.json").writeText(com.mangapill.app.data.download.ChapterDownloads.encodeChapters(chapters))
        if (history) {
            listOf(0, 2, 3, 5).forEachIndexed { n, i -> db.historyDao().upsertHistory(ReadingHistoryEntity("mangapill:$i", "ch12", 12f, 3 + n, 37f + n * 10, now - n * 3_600_000L)) }
            listOf(0, 1, 4, 7, 8).forEach { db.bookmarkDao().upsertBookmark(BookmarkEntity("mangapill:$it", "READING", now - it)) }
            prefs.addRecentSearch("lantern"); prefs.addRecentSearch("iron tide")
        }
    }

    fun settle(ms: Long = 2500) {
        repeat((ms / 100).toInt()) {
            rule.mainClock.advanceTimeBy(100); org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100)); Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle()
        }
    }
    fun shot(name: String) = captureScreenRoboImage("build/screenshots/$name.png")
    var offline = false
    fun online() {
        coil.Coil.setImageLoader(app.newImageLoader().newBuilder().allowHardware(false).build())
        if (offline) return
        val cm = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }
    fun launch() { online(); rule.mainClock.autoAdvance = false; ActivityScenario.launch(MainActivity::class.java); settle(5000) }
    @Suppress("TooGenericExceptionCaught") // one missing button must not end the tour
    fun step(name: String, block: () -> Unit) { try { block(); settle(); shot(name) } catch (e: Throwable) { println("STEP $name failed: ${e.message?.take(600)}") } }
    fun tap(text: String) = rule.onAllNodesWithText(text).onLast().performClick()
    fun tapDesc(d: String) = rule.onAllNodesWithContentDescription(d).onFirst().performClick()

    @Test fun offlineDetails() { offline = true; seed(); launch(); tap("Library"); settle(); tap("Lantern Keeper"); settle(9000); shot("40-offline-details") }
    @Test fun account() { seed(); app.repository.prefs.setTheme(AppTheme.LIGHT); launch(); tap("Settings"); settle(); step("41-light-account") { tapDesc("Account") } }
    @Test fun onboarding() { seed(history = false, onboarded = false); launch(); shot("01-onboarding") }
    @Test fun homeTour() {
        seed(); launch(); shot("02-home")
        step("03-home-scrolled") { rule.onRoot().performTouchInput { swipeUp(bottom * .85f, bottom * .2f, 300) } }
        step("04-home-bottom") { repeat(6) { rule.onAllNodes(hasScrollToIndexAction()).onFirst().performTouchInput { swipeUp(bottom * .9f, bottom * .1f, 100) }; settle(800) } }
    }
    @Test fun search() {
        seed(); launch(); tap("Search"); settle()
        shot("05-search-idle")
        step("06-search-typing") { rule.onNode(hasSetTextAction()).performTextInput("lantern"); settle(30000) }
        step("07-search-submitted") { rule.onNode(hasSetTextAction()).performImeAction(); settle(8000) }
        step("08-search-filters") { tapDesc("Filters") }
    }
    @Test fun library() {
        seed(); launch(); tap("Library"); settle(); shot("09-library-history")
        step("10-library-mylist") { tap("My List") }
        step("11-library-clear-confirm") { tap("History"); settle(); tapDesc("Clear history") }
    }
    private fun seedUpdates() = runBlocking {
        val db = AppDatabase.getInstance(app)
        val now = System.currentTimeMillis()
        listOf(1, 4, 7).forEachIndexed { n, i -> db.updatesDao().upsert(SeriesUpdateEntity("mangapill:$i", 30f + n, n + 1, now - n * 7_200_000L, now)) }
        app.repository.prefs.updatesCheckedAt = now - 3_600_000L
        db.bookmarkDao().upsertBookmark(BookmarkEntity("mangapill:8", "COMPLETED", now - 8))
    }

    private fun updatesTour(prefix: String) {
        seed(); seedUpdates(); launch(); tap("Library"); settle()
        step("$prefix-updates") { tap("Updates") }
        step("$prefix-mylist") { tap("My List") }
        step("$prefix-category") { rule.onAllNodesWithText("Lantern Keeper", substring = true).onFirst().performTouchInput { longClick(durationMillis = 900) } }
    }

    private fun settingsTour(prefix: String) {
        seed(); launch(); tap("Settings"); settle()
        step("$prefix-new-chapters") { rule.onNodeWithText("Check for new chapters").performScrollTo() }
        step("$prefix-backup") { rule.onNodeWithText("Clear search history").performScrollTo() }
    }

    @Test fun savedDetails() {
        seed(); launch(); tap("Library"); settle(); tap("Lantern Keeper"); settle(9000); shot("54-saved-details")
        step("55-saved-details-category") { rule.onNodeWithText("In My List", substring = true).performClick() }
    }
    @Test fun updates() = updatesTour("50")
    @Test fun updatesSettings() = settingsTour("51")
    @Test @Config(qualifiers = "w320dp-h568dp-port-xhdpi", fontScale = 1.3f) fun smallUpdates() = updatesTour("52")
    @Test fun lightUpdates() { app.repository.prefs.setTheme(AppTheme.LIGHT); updatesTour("53") }

    private fun seedImport() = runBlocking {
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(200, 300, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3A6EA5.toInt()) }
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val zip = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(zip).use { z -> z.putNextEntry(java.util.zip.ZipEntry("1.png")); z.write(png); z.closeEntry() }
        fun file(name: String, bytes: ByteArray) = object : com.mangapill.app.data.imports.ImportSource {
            override fun name() = name
            override fun size() = bytes.size.toLong()
            override fun open() = java.io.ByteArrayInputStream(bytes)
        }
        val local = app.repository.local!!
        local.import(listOf(file("Paper Moon v01.cbz", zip.toByteArray()), file("Scan.pdf", "%PDF-1.7".toByteArray())))
        kotlinx.coroutines.withTimeout(20_000) { local.status.first { !it.running } }
    }
    private fun deviceTour(prefix: String) {
        seed(); seedImport(); launch(); tap("Library"); settle()
        step("$prefix-on-device") { tap("On device"); settle(); tap("On device") }
    }
    @Test fun onDevice() = deviceTour("60")
    @Test @Config(qualifiers = "w320dp-h568dp-port-xhdpi", fontScale = 1.3f) fun smallOnDevice() = deviceTour("61")
    @Test fun onDeviceEmpty() { seed(); launch(); tap("Library"); settle(); step("62-on-device-empty") { tap("On device") } }
    @Test fun libraryEmpty() { seed(history = false); launch(); tap("Library"); settle(); shot("12-library-empty") }
    @Test fun details() {
        seed(); launch(); tap("Library"); settle(); tap("Lantern Keeper"); settle(12000); shot("13-details")
        step("14-details-chapters") { rule.onRoot().performTouchInput { swipeUp(bottom * .9f, bottom * .15f, 300) } }
        step("15-reader-controls") { rule.onRoot().performTouchInput { swipeDown(bottom * .2f, bottom * .95f, 300) }; settle(); rule.onNodeWithText("Resume Ch. 12").performClick(); settle(6000) }
        step("16-reader-immersive") { rule.onRoot().performTouchInput { click(center) } }
        step("17-reader-paged") { rule.onRoot().performTouchInput { click(center) }; settle(); tap("Webtoon"); settle(3000) }
    }
    @Test fun appUpdate() {
        seed(); app.appUpdates.record(com.mangapill.app.data.update.UpdateInfo("9.9.9", "Two pages side by side on tablets.", "https://github.com/x/y.apk", null, "2026-12-24"))
        launch(); shot("39-update-notice"); step("39-update-settings") { tap("Update") }
    }
    @Test fun peek() { seed(); launch(); step("18-peek") { rule.onAllNodesWithText("Iron Tide", substring = true).onFirst().performTouchInput { longClick(durationMillis = 900) }; settle(6000) } }
    @Test fun settings() {
        seed(); launch(); tap("Settings"); settle(); shot("19-settings")
        step("20-settings-2") { rule.onRoot().performTouchInput { swipeUp(bottom * .85f, bottom * .15f, 300) } }
        step("21-settings-3") { rule.onRoot().performTouchInput { swipeUp(bottom * .85f, bottom * .05f, 100) } }
    }
    @Test fun light() {
        seed(); app.repository.prefs.setTheme(AppTheme.LIGHT); launch(); shot("22-light-home")
        step("23-light-settings") { tap("Settings") }
        step("24-light-details") { tap("Library"); settle(); tap("Lantern Keeper"); settle(8000) }
        step("25-light-account") { tap("Home") }
    }
    @Test @Config(qualifiers = "w320dp-h568dp-port-xhdpi", fontScale = 1.3f) fun small() {
        seed(); launch(); shot("26-small-home")
        step("27-small-search") { tap("Search") }
        step("28-small-filters") { tapDesc("Filters") }
    }
    @Test @Config(qualifiers = "w320dp-h568dp-port-xhdpi", fontScale = 1.3f) fun smallDetails() {
        seed(); launch(); tap("Library"); settle(); shot("29-small-library"); step("30-small-details") { tap("Lantern Keeper"); settle(8000) }
    }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() {
        seed(); launch(); shot("31-tablet-home"); step("32-tablet-library") { tap("Library") }
        step("33-tablet-details") { tap("Lantern Keeper"); settle(8000) }
    }
    /** Opens the downloaded chapter by the widget's link, at [page]. */
    private fun readerTour(prefix: String) {
        seed(); app.repository.prefs.setReaderMode(com.mangapill.app.data.model.ReaderMode.MANGA_RTL)
        online(); rule.mainClock.autoAdvance = false
        val link = android.net.Uri.parse("mangapill://read?src=mangapill&manga=0&chapter=ch12&num=12")
        ActivityScenario.launch<MainActivity>(android.content.Intent(android.content.Intent.ACTION_VIEW, link, app, MainActivity::class.java))
        settle(12000); shot("$prefix-reader")
        step("$prefix-options") { tapDesc("Reader options") }
    }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tabletReader() = readerTour("36-tablet")
    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi") fun landscapeReader() = readerTour("37-land")
    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi") fun landscape() {
        seed(); launch(); shot("34-land-home"); step("35-land-filters") { tap("Categories") }
    }
}

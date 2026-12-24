package com.mangapill.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.model.BookmarkStatus
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.sync.CloudSync
import com.mangapill.app.data.sync.CollectionSpec
import com.mangapill.app.data.sync.KeyValueStore
import com.mangapill.app.data.sync.LibrarySync
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A changed category reaches other devices, also with devices on the previous version around. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class CategorySyncTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val cloud = FakeCloud()
    private val databases = ArrayList<AppDatabase>()

    @After fun close() = databases.forEach { it.close() }

    private fun sync(
        specs: Map<String, CollectionSpec>, kv: HashMap<String, String>,
        read: suspend () -> Map<String, Any?>, write: suspend (Map<String, Any?>) -> Unit,
        upgrade: (String, Any?) -> Any? = { _, d -> d }, optional: Set<String> = emptySet()
    ) = CloudSync(
        "https://p.test", "k".repeat(40), "mangapill", specs,
        object : KeyValueStore {
            override fun get(key: String) = kv[key]
            override fun set(key: String, value: String?) { if (value == null) kv.remove(key) else kv[key] = value }
        },
        OkHttpClient.Builder().addInterceptor(cloud).build(), read, write, upgrade, optional
    )

    /** This version, with a database of its own. */
    private inner class Device {
        private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build().also { databases += it }
        private val prefs = AppPrefs(ctx)
        private val repo = MangaRepository(db, prefs)
        val sync = sync(
            LibrarySync.collections, HashMap(),
            { LibrarySync.read(db, prefs) }, { LibrarySync.write(db, prefs, it) }, LibrarySync::upgrade, setOf("categories")
        )

        private fun manga(id: String) = Manga(id, "Title $id", id, "")
        fun save(id: String) = runBlocking { repo.toggleBookmark(manga(id)) }
        fun remove(id: String) = save(id)
        fun move(id: String, status: BookmarkStatus) = runBlocking { repo.setBookmarkStatus(manga(id), status) }
        fun status(id: String) = runBlocking { repo.bookmarkStatus("mangapill", id).first() }
        fun saved() = runBlocking { db.bookmarkDao().getAllBookmarks().map { it.mangaId.removePrefix("mangapill:") }.toSet() }
        fun signIn() = runBlocking { sync.signIn("me@b.c", "right") }
        fun sync() = runBlocking { sync.syncNow() }
    }

    /** The released app: whole bookmark rows, compared by content, and no "categories". */
    private inner class OldDevice {
        var saved = LinkedHashMap<String, String>()
        private val sync = sync(
            mapOf("bookmarks" to CollectionSpec.Records({ it.optString("mangaId") })), HashMap(),
            { mapOf("bookmarks" to JSONArray(saved.values.map { JSONObject(it) })) },
            { state ->
                val rows = state["bookmarks"] as JSONArray
                saved = LinkedHashMap((0 until rows.length()).map { rows.getJSONObject(it) }.associate {
                    it.getString("mangaId") to JSONObject().put("mangaId", it.getString("mangaId")).put("status", it.getString("status"))
                        .put("addedAt", it.getLong("addedAt")).toString()
                })
            }
        )

        fun save(id: String) {
            saved["mangapill:$id"] = """{"mangaId":"mangapill:$id","status":"READING","addedAt":100}"""
        }
        fun ids() = saved.keys.map { it.removePrefix("mangapill:") }.toSet()
        fun signIn() = runBlocking { sync.signIn("me@b.c", "right") }
        fun sync() = runBlocking { sync.syncNow() }
    }

    @Test fun aChangedCategoryReachesTheOtherDevice() {
        val phone = Device().apply { save("a"); signIn() }
        val tablet = Device().apply { signIn() }
        phone.move("a", BookmarkStatus.COMPLETED); phone.sync()
        tablet.sync()
        assertEquals(BookmarkStatus.COMPLETED, tablet.status("a"))
        tablet.move("a", BookmarkStatus.READING); tablet.sync()
        phone.sync()
        assertEquals(BookmarkStatus.READING, phone.status("a"))
    }

    @Test fun aRemovedTitleStaysRemovedAndSavedAgainStartsAsReading() {
        val phone = Device().apply { save("a"); signIn() }
        val tablet = Device().apply { signIn() }
        phone.move("a", BookmarkStatus.DROPPED); phone.sync(); tablet.sync()
        tablet.remove("a"); tablet.sync()
        phone.sync()
        assertEquals(emptySet<String>(), phone.saved())
        Thread.sleep(5)
        phone.save("a"); phone.sync(); tablet.sync()
        assertEquals(BookmarkStatus.READING, tablet.status("a"))
    }

    @Test fun aDeviceOnThePreviousVersionLosesNothingAndCannotUndoACategory() {
        val oldPhone = OldDevice().apply { save("a"); save("b"); signIn() }
        val new = Device().apply { signIn() }
        new.move("a", BookmarkStatus.COMPLETED); new.sync()
        oldPhone.save("c"); oldPhone.sync()
        // Right after the old app's write, a device that signs in already gets the category.
        val tablet = Device().apply { signIn() }
        assertEquals(BookmarkStatus.COMPLETED, tablet.status("a"))
        assertEquals(setOf("a", "b", "c"), tablet.saved())
        assertEquals(setOf("a", "b", "c"), oldPhone.ids())
    }

    @Test fun aTitleRemovedAfterBeingMovedDoesNotComeBackFromAnOldDevice() {
        val new = Device().apply { save("a"); signIn() }
        new.move("a", BookmarkStatus.PLAN_TO_READ); new.sync()
        val oldPhone = OldDevice().apply { signIn() }
        new.remove("a"); new.sync()
        oldPhone.sync()
        new.sync()
        assertEquals(emptySet<String>(), oldPhone.ids())
        assertEquals(emptySet<String>(), new.saved())
    }

    @Test fun aServerThatRefusesCategoriesStillSyncsTheRest() {
        cloud.refusedKind = "categories"
        val phone = Device().apply { save("a"); signIn() }
        phone.move("a", BookmarkStatus.COMPLETED); phone.sync()
        assertNull(phone.sync.status.value.error)
        val tablet = Device().apply { signIn() }
        assertEquals(setOf("a"), tablet.saved())
        phone.sync()
        assertEquals(BookmarkStatus.COMPLETED, phone.status("a"))
    }
}

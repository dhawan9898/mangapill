package com.mangapill.app.data

import com.mangapill.app.data.sync.CloudSync
import com.mangapill.app.data.sync.CollectionSpec
import com.mangapill.app.data.sync.KeyValueStore
import com.mangapill.app.data.sync.LibrarySync
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** A changed category reaches other devices, also with devices on the previous version around. */
class CategorySyncTest {
    private val cloud = FakeCloud()

    /** [old]: the released app, which compares saved titles by id only and does not know updatedAt. */
    private inner class Device(private val old: Boolean = false) {
        private val kv = HashMap<String, String>()
        var saved = LinkedHashMap<String, JSONObject>()
        private val specs: Map<String, CollectionSpec> = mapOf(
            "bookmarks" to if (old) CollectionSpec.Records({ it.optString("mangaId") }) else LibrarySync.collections.getValue("bookmarks")
        )
        val sync = CloudSync(
            "https://p.test", "k".repeat(40), "mangapill", specs,
            object : KeyValueStore {
                override fun get(key: String) = kv[key]
                override fun set(key: String, value: String?) { if (value == null) kv.remove(key) else kv[key] = value }
            },
            OkHttpClient.Builder().addInterceptor(cloud).build(),
            read = { mapOf("bookmarks" to JSONArray(saved.values.map { JSONObject(it.toString()) })) },
            write = { state ->
                val rows = state["bookmarks"] as JSONArray
                saved = LinkedHashMap((0 until rows.length()).map { rows.getJSONObject(it) }.associate { row ->
                    if (old) row.remove("updatedAt")
                    row.getString("mangaId") to row
                })
            }
        )

        fun save(id: String, status: String = "READING", addedAt: Long = 100) {
            saved[id] = JSONObject().put("mangaId", id).put("status", status).put("addedAt", addedAt)
        }

        fun move(id: String, status: String, at: Long) { saved.getValue(id).put("status", status).put("updatedAt", at) }
        fun status(id: String) = saved[id]?.getString("status")
        fun signIn() = runBlocking { sync.signIn("me@b.c", "right") }
        fun sync() = runBlocking { sync.syncNow() }
    }

    @Test fun aChangedCategoryReachesTheOtherDevice() {
        val phone = Device().apply { save("a"); signIn() }
        val tablet = Device().apply { signIn() }
        phone.move("a", "COMPLETED", 200); phone.sync()
        tablet.sync()
        assertEquals("COMPLETED", tablet.status("a"))
        tablet.move("a", "DROPPED", 300); tablet.sync()
        phone.sync()
        assertEquals("DROPPED", phone.status("a"))
    }

    @Test fun removingAMovedTitleStillRemovesIt() {
        val phone = Device().apply { save("a"); signIn() }
        val tablet = Device().apply { signIn() }
        phone.move("a", "COMPLETED", 200); phone.sync(); tablet.sync()
        tablet.saved.remove("a"); tablet.sync()
        phone.sync()
        assertEquals(emptySet<String>(), phone.saved.keys)
        assertEquals(emptySet<String>(), tablet.saved.keys)
    }

    @Test fun aDeviceOnThePreviousVersionLosesNothingAndCannotUndoACategory() {
        val oldPhone = Device(old = true).apply { save("a"); save("b"); signIn() }
        val new = Device().apply { signIn() }
        new.move("a", "COMPLETED", 200); new.sync()
        // The old app keeps its own copy of "a" and writes it back without the change time.
        oldPhone.save("c", addedAt = 300); oldPhone.sync()
        new.sync()
        assertEquals("COMPLETED", new.status("a"))
        assertEquals(setOf("a", "b", "c"), new.saved.keys)
        oldPhone.sync()
        assertEquals(setOf("a", "b", "c"), oldPhone.saved.keys)
        // The old app's write left the cloud copy without the category's time; the next sync of the
        // device that moved it puts it back, and another updated device gets it.
        val tablet = Device().apply { signIn() }
        new.sync()
        tablet.sync()
        assertEquals("COMPLETED", tablet.status("a"))
    }

    @Test fun removalOnTheOldVersionStillCounts() {
        val oldPhone = Device(old = true).apply { save("a"); signIn() }
        val new = Device().apply { signIn() }
        new.move("a", "COMPLETED", 200); new.sync()
        oldPhone.sync()
        oldPhone.saved.remove("a"); oldPhone.sync()
        new.sync()
        // The new device had moved it, after the removal's base: it stays only if it changed since the last sync.
        assertEquals(emptySet<String>(), new.saved.keys)
    }
}

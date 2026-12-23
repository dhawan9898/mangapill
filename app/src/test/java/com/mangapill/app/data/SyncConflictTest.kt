package com.mangapill.app.data

import com.mangapill.app.data.sync.AccountChange
import com.mangapill.app.data.sync.CloudSync
import com.mangapill.app.data.sync.CollectionSpec
import com.mangapill.app.data.sync.KeyValueStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two devices at once, and two accounts on one device. */
class SyncConflictTest {
    private val specs = mapOf("history" to CollectionSpec.Records({ it.optString("id") }, { it.optLong("at") }))
    private val cloud = FakeCloud()

    private inner class Device(json: String, val kv: HashMap<String, String> = HashMap()) {
        var history = JSONArray(json)
        val sync = CloudSync(
            "https://p.test", "k".repeat(40), "mangapill", specs,
            object : KeyValueStore {
                override fun get(key: String) = kv[key]
                override fun set(key: String, value: String?) { if (value == null) kv.remove(key) else kv[key] = value }
            },
            OkHttpClient.Builder().addInterceptor(cloud).build(),
            read = { mapOf("history" to JSONArray(history.toString())) },
            write = { history = it["history"] as JSONArray }
        )
        fun ids() = ids(history)
    }

    private fun ids(value: Any?) = (value as? JSONArray)?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") }.toSet() }.orEmpty()
    private fun cloudIds(user: String) = ids(cloud.data(user, "history"))

    @Test fun readingUploadedBetweenAnotherDevicesDownloadAndUploadSurvives() = runBlocking {
        val phone = Device("""[{"id":"A","at":1}]""")
        val tablet = Device("[]")
        phone.sync.signIn("me@b.c", "right"); tablet.sync.signIn("me@b.c", "right")
        phone.history = JSONArray("""[{"id":"NEW","at":9},{"id":"A","at":1}]""")
        tablet.history = JSONArray("""[{"id":"T","at":8},{"id":"A","at":1}]""")
        cloud.afterPull = { runBlocking { phone.sync.syncNow() } }
        tablet.sync.syncNow()
        phone.sync.syncNow()
        assertEquals(setOf("NEW", "A", "T"), phone.ids())
        assertEquals(setOf("NEW", "A", "T"), tablet.ids())
        assertEquals(setOf("NEW", "A", "T"), cloudIds("me"))
        assertNull(tablet.sync.status.value.error)
    }

    @Test fun twoFirstSyncsAtOnceKeepBothLibraries() = runBlocking {
        val phone = Device("""[{"id":"P","at":1}]""")
        val tablet = Device("""[{"id":"T","at":2}]""")
        cloud.afterPull = { runBlocking { phone.sync.signIn("me@b.c", "right") } }
        tablet.sync.signIn("me@b.c", "right")
        assertEquals(setOf("P", "T"), cloudIds("me"))
    }

    @Test fun aRowWithoutAVersionIsStillReplacedSafely() = runBlocking {
        cloud.put("me", "history", JSONArray("""[{"id":"OLD","at":1}]"""), updatedAt = null)
        val phone = Device("""[{"id":"P","at":2}]""")
        phone.sync.signIn("me@b.c", "right")
        assertEquals(setOf("OLD", "P"), cloudIds("me"))
    }

    @Test fun readingDuringTheUploadIsNotOverwritten() = runBlocking {
        val phone = Device("""[{"id":"A","at":1}]""")
        phone.sync.signIn("me@b.c", "right")
        cloud.put("me", "history", JSONArray("""[{"id":"A","at":1},{"id":"B","at":2}]"""))
        phone.history = JSONArray("""[{"id":"C","at":3},{"id":"A","at":1}]""")
        cloud.onUpload = { phone.history = JSONArray("""[{"id":"A","at":7},{"id":"C","at":3}]""") }
        phone.sync.syncNow()
        assertEquals(setOf("A", "B", "C"), phone.ids())
        assertEquals(7, (0 until phone.history.length()).map { phone.history.getJSONObject(it) }.first { it.getString("id") == "A" }.getInt("at"))
    }

    @Test fun anotherAccountIsAskedAboutBeforeAnythingIsUploaded() = runBlocking {
        val phone = Device("""[{"id":"private","at":1}]""")
        phone.sync.signIn("me@b.c", "right"); phone.sync.signOut()
        phone.sync.signIn("other@b.c", "right")
        assertTrue(phone.sync.status.value.otherAccountsLibrary)
        phone.sync.syncNow()
        assertEquals(emptySet<String>(), cloudIds("other"))
        // The question is still open after a restart.
        assertTrue(Device("[]", phone.kv).sync.status.value.otherAccountsLibrary)

        phone.sync.resolveAccountChange(AccountChange.MERGE)
        assertFalse(phone.sync.status.value.otherAccountsLibrary)
        assertEquals(setOf("private"), cloudIds("other"))
    }

    @Test fun replacingTakesTheNewAccountsLibraryAndLeavesBothCloudsAlone() = runBlocking {
        cloud.put("other", "history", JSONArray("""[{"id":"theirs","at":3}]"""))
        val phone = Device("""[{"id":"private","at":1}]""")
        phone.sync.signIn("me@b.c", "right"); phone.sync.signOut()
        phone.sync.signIn("other@b.c", "right")
        phone.sync.resolveAccountChange(AccountChange.REPLACE)
        assertEquals(setOf("theirs"), phone.ids())
        assertEquals(setOf("theirs"), cloudIds("other"))
        assertEquals(setOf("private"), cloudIds("me"))
    }

    @Test fun theSameAccountAndAnEmptyPhoneAreNotAsked() = runBlocking {
        val phone = Device("""[{"id":"A","at":1}]""")
        phone.sync.signIn("me@b.c", "right"); phone.sync.signOut(); phone.sync.signIn("me@b.c", "right")
        assertFalse(phone.sync.status.value.otherAccountsLibrary)
        phone.sync.signOut(); phone.history = JSONArray("[]"); phone.sync.signIn("other@b.c", "right")
        assertFalse(phone.sync.status.value.otherAccountsLibrary)
    }

    @Test fun aSignInFromBeforeTheUpdateKeepsSyncingAndOwnsItsLibrary() = runBlocking {
        val before = hashMapOf(
            "cloud_session" to """{"access":"me","refresh":"r","expires":${System.currentTimeMillis() + 3_600_000},"user":"me","email":"me@b.c"}""",
            "cloud_synced_at" to "1", "cloud_base" to """{"user":"me","state":{"history":[{"id":"A","at":1}]}}"""
        )
        cloud.put("me", "history", JSONArray("""[{"id":"A","at":1}]"""))
        val phone = Device("""[{"id":"A","at":5}]""", before)
        phone.sync.syncNow()
        assertNull(phone.sync.status.value.error)
        assertEquals("me@b.c", phone.sync.status.value.email)
        phone.sync.signOut(); phone.sync.signIn("other@b.c", "right")
        assertTrue(phone.sync.status.value.otherAccountsLibrary)
    }

    @Test fun signingOutWhileTheSessionIsRenewedStaysSignedOut() = runBlocking {
        cloud.expiresIn = 1
        val phone = Device("""[{"id":"A","at":1}]""")
        cloud.onRefresh = { runBlocking { phone.sync.signOut() } }
        phone.sync.signIn("me@b.c", "right")
        assertNull(phone.sync.status.value.email)
        assertNull(phone.kv["cloud_session"])
    }
}

package com.mangapill.app.data

import com.mangapill.app.data.sync.KeyValueStore
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ErrorReporterTest {
    private val kv = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** The threads that wrote to the store. */
    private val writers = java.util.concurrent.CopyOnWriteArrayList<Thread>()
    private val sent = ArrayList<JSONArray>()
    private val auth = ArrayList<String?>()
    private var online = true
    private var code = 201

    private val server = Interceptor { chain ->
        if (!online) throw IOException("offline")
        val request = chain.request()
        sent += JSONArray(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        auth += request.header("Authorization")
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Created")
            .body("".toResponseBody("application/json".toMediaType())).build()
    }

    private fun setup(token: String? = "user-token") = ErrorReporter.configure(
        "https://project.supabase.test", "k".repeat(40), "1.0.20", "Android 17 (samsung SM-S928U1)",
        object : KeyValueStore {
            override fun get(key: String) = kv[key]
            override fun set(key: String, value: String?) {
                writers += Thread.currentThread()
                if (value == null) kv.remove(key) else kv[key] = value
            }
        },
        { token }, OkHttpClient.Builder().addInterceptor(server).build()
    )

    @After fun reset() = ErrorReporter.resetForTests()

    @Test fun urlsLoseTheirQueryAndSecretsAreRemoved() = runBlocking {
        assertEquals("GET https://api.mangadex.org/manga/1 failed", ErrorReporter.scrubUrls("GET https://api.mangadex.org/manga/1?token=abc&x=1 failed"))
        setup()
        ErrorReporter.report("source", "MangaDex: timeout https://api.mangadex.org/x?key=SECRET", IOException("x"),
            mapOf("url" to "https://h/y?sig=SECRET", "password" to "p", "nested" to mapOf("authorization" to "Bearer z", "ok" to 1)))
        ErrorReporter.flush()
        val body = sent.single().toString()
        assertFalse(body, body.contains("SECRET") || body.contains("Bearer z") || body.contains("\"p\""))
        assertEquals("MangaDex: timeout https://api.mangadex.org/x", sent.single().getJSONObject(0).getString("message"))
    }

    @Test fun theSameErrorIsSentOncePerSessionAndCounted() = runBlocking {
        setup()
        repeat(4) { ErrorReporter.report("image", "Image failed from cdn.example: HTTP ${500 + it}") }
        ErrorReporter.report("download", "Chapter download failed: disk full")
        ErrorReporter.flush()
        val rows = sent.single()
        assertEquals(2, rows.length())
        assertEquals(4, rows.getJSONObject(0).getInt("occurrences"))
        assertEquals("mangapill", rows.getJSONObject(0).getString("app"))
        assertEquals("Bearer user-token", auth.single())
    }

    @Test fun reportsWaitWhileOfflineAndGoOutLater() = runBlocking {
        online = false
        setup()
        ErrorReporter.report("crash", "java.lang.IllegalStateException: boom", IllegalStateException("boom"))
        ErrorReporter.flush()
        assertTrue(sent.isEmpty())
        assertTrue("kept for the next start", kv["error_queue"]!!.contains("boom"))
        online = true
        ErrorReporter.flush()
        assertEquals("crash", sent.single().getJSONObject(0).getString("kind"))
        assertTrue(sent.single().getJSONObject(0).getString("stack").contains("IllegalStateException"))
        assertNull("queue emptied once sent", kv["error_queue"])
    }

    @Test fun aPersonalServersKeyIsNeverReported() = runBlocking {
        kv["error_queue"] = """[{"message":"old http://nas/api/opds/SECRETKEY/x","context":{"url":"http://nas/api/opds/SECRETKEY/x"}}]"""
        setup()
        val url = "http://192.168.1.5:5000/api/opds/SECRETKEY/series/3"
        ErrorReporter.report("source", "Kavita: HTTP 500 $url", IOException("failed $url"), mapOf("url" to url, "manga" to "s:$url"))
        ErrorReporter.flush()
        val body = sent.single().toString()
        assertEquals("the queued one is sent too", 2, sent.single().length())
        assertFalse(body, body.contains("SECRETKEY"))
        assertTrue(body, body.contains("192.168.1.5"))
    }

    @Test fun reportsAreKeptWhileTheServerIsBusy() = runBlocking {
        setup()
        ErrorReporter.report("download", "disk full")
        for (busy in listOf(429, 408)) { code = busy; ErrorReporter.flush(); assertTrue(kv["error_queue"]!!.contains("disk full")) }
        code = 400; ErrorReporter.flush()
        assertNull("refused for good", kv["error_queue"])
    }

    @Test fun reportingDoesNotWriteToStorageOnTheCallersThread() {
        online = false
        setup()
        repeat(3) { ErrorReporter.report("source", "slow") }
        assertFalse(Thread.currentThread() in writers)
        val end = System.currentTimeMillis() + 5_000
        while (kv["error_queue"]?.contains("\"occurrences\":3") != true && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("saved shortly after", kv["error_queue"]!!.contains("\"occurrences\":3"))
        assertTrue(kv["recent_problems"]!!.contains("slow"))
    }

    @Test fun aCrashIsSavedBeforeReportReturns() {
        online = false
        setup()
        ErrorReporter.report("crash", "java.lang.Error: gone")
        assertTrue(kv["error_queue"]!!.contains("gone"))
    }

    @Test fun fingerprintsGroupVariants() {
        assertEquals(ErrorReporter.fingerprint("image", "Image failed from https://a.com/p/1.jpg?x=1", null), ErrorReporter.fingerprint("image", "Image failed from https://a.com/p/2.jpg", null))
        assertNotEquals(ErrorReporter.fingerprint("image", "failed from https://a.com/1", null), ErrorReporter.fingerprint("image", "failed from https://b.com/1", null))
    }

    @Test fun nothingHappensBeforeConfigure() {
        ErrorReporter.report("error", "before setup")
        assertTrue(sent.isEmpty())
    }
}

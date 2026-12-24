package com.mangapill.app.data

import com.mangapill.app.data.opds.PersonalUrls
import com.mangapill.app.data.scraper.LocalScraper
import com.mangapill.app.data.sync.KeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Sends what goes wrong in the app to the app_errors table shared with AniStream and CineStream
 * (supabase/errors.sql in those repositories), so failures seen on the phone can be looked at and
 * fixed: crashes, source failures, chapters that cannot be opened, images that do not load,
 * failed downloads, sync and update problems.
 *
 * Reporting must never make things worse, so: [report] never throws and only queues; the same error
 * is sent once per app session (later sightings are counted); a session sends at most
 * [MAX_PER_SESSION] reports; reports wait in storage while offline; URLs lose their query strings
 * and keys, personal servers are reported by host only, and secrets are removed from the context. Until [configure] is called nothing is sent.
 */
object ErrorReporter {
    private const val APP = "mangapill"
    private const val MAX_PER_SESSION = 150
    private const val MAX_QUEUED = 60
    private val RETRY_CODES = setOf(401, 408, 429)
    private const val QUEUE_KEY = "error_queue"
    private val JSON_TYPE = "application/json".toMediaType()

    private class Config(
        val url: String, val key: String, val version: String, val device: String,
        val store: KeyValueStore, val token: () -> String?, val client: OkHttpClient
    )

    /** Hosts of the reader's own servers: nothing but the host of their addresses is reported. */
    @Volatile var personalHosts: Set<String> = emptySet()

    @Volatile private var config: Config? = null
    private val lock = Any()
    /**
     * Keeps store writes in order without holding [lock] across them: a write that stalls must not
     * stall everyone who reports or reads. Taken before [lock], never while holding it.
     */
    private val writes = Any()
    /** A burst of reports is written to storage once. */
    private const val SAVE_DELAY_MS = 300L
    private var saveJob: Job? = null
    private var savePending = false
    private val queue = ArrayList<JSONObject>()
    private val seen = HashMap<String, JSONObject>()
    private var sentThisSession = 0
    private val sessionId = UUID.randomUUID().toString().replace("-", "").take(20)
    private val scope = appScope("errors", report = false)
    private val sending = Mutex()
    private var flushJob: Job? = null

    fun configure(
        url: String, key: String, version: String, device: String, store: KeyValueStore,
        token: () -> String?, client: OkHttpClient
    ) {
        val c = Config(url.trimEnd('/'), key, version, device, store, token, client.newBuilder()
            .callTimeout(15, TimeUnit.SECONDS).build())
        synchronized(lock) {
            config = c
            runCatching {
                val saved = JSONArray(c.store.get(QUEUE_KEY) ?: "[]")
                // Cleaned again: an older version may have queued addresses with a key in them.
                val restored = (0 until saved.length()).mapNotNull { saved.optJSONObject(it) }.onEach { row ->
                    for (k in listOf("message", "stack")) if (row.has(k)) row.put(k, scrubUrls(row.optString(k)))
                    row.optJSONObject("context")?.let { ctx -> row.put("context", JSONObject(scrubUrls(ctx.toString().replace("\\/", "/")))) }
                }
                queue.addAll(0, restored)
                while (queue.size > MAX_QUEUED) queue.removeAt(0)
            }
            // Read now, so that reporting never has to wait for storage.
            loadRecent(c)
        }
        if (queue.isNotEmpty()) schedule(3_000)
    }

    /**
     * Removes query strings, fragments, sign-ins and keys from every URL in a text (see
     * [PersonalUrls.forReport]), and the ids of imported files.
     */
    fun scrubUrls(text: String): String = LocalScraper.PRIVATE_ID.replace(PersonalUrls.forReport(text, personalHosts), "[local]")

    /** Same error, same fingerprint: digits, ids and URLs are blurred so variants group together. */
    fun fingerprint(kind: String, message: String, stack: String?): String {
        val normal = message
            .replace(Regex("""https?://([^/\s]+)\S*"""), "$1")
            .replace(Regex("""\b[0-9a-fA-F]{8,}\b"""), "#")
            .replace(Regex("""\d+"""), "#")
            .take(300)
        val frame = stack?.lineSequence()?.map { it.trim() }?.firstOrNull { it.startsWith("at com.mangapill") }
            ?.replace(Regex(""":\d+\)$"""), ")").orEmpty()
        var h = 5381
        for (ch in "$kind|$normal|$frame") h = (h shl 5) + h + ch.code
        return "$kind:" + Integer.toUnsignedString(h, 36)
    }

    private fun clip(text: String, max: Int) = if (text.length > max) text.take(max - 1) + "…" else text

    private fun clean(value: Any?, depth: Int = 0): Any? = when (value) {
        null -> JSONObject.NULL
        is Number, is Boolean -> value
        is String -> clip(scrubUrls(value), 500)
        is Throwable -> clip(scrubUrls(value.message ?: value.javaClass.simpleName), 500)
        is Map<*, *> -> if (depth > 3) "…" else JSONObject().also { o ->
            value.entries.take(40).forEach { (k, v) ->
                val name = k.toString()
                o.put(name, if (Regex("token|password|secret|authorization|apikey|cookie", RegexOption.IGNORE_CASE).containsMatchIn(name)) "[removed]" else clean(v, depth + 1))
            }
        }
        is Collection<*> -> if (depth > 3) "…" else JSONArray(value.take(30).map { clean(it, depth + 1) })
        else -> clip(value.toString(), 500)
    }

    /** Writes the queue and the recent problems to storage, on the calling thread. */
    private fun save() {
        val c = config ?: return
        synchronized(writes) {
            val (queued, problems) = synchronized(lock) {
                savePending = false
                val rows = if (queue.isEmpty()) null else JSONArray(queue.takeLast(MAX_QUEUED)).toString()
                rows to if (recent.isEmpty()) null else JSONArray(recent.map {
                    JSONObject().put("at", it.at).put("kind", it.kind).put("message", it.message).put("count", it.count)
                }).toString()
            }
            runCatching { c.store.set(QUEUE_KEY, queued) }
            runCatching { c.store.set(RECENT_KEY, problems) }
        }
    }

    /** [save] on the reporter's own scope: [report] is often called from the main thread. */
    private fun saveSoon() {
        synchronized(lock) {
            if (config == null || savePending) return
            savePending = true
            saveJob = scope.launch {
                delay(SAVE_DELAY_MS)
                save()
            }
        }
    }

    /**
     * Records a failure. [context] says what was being done (source, title, chapter...); it is
     * cleaned of query strings and secrets before it leaves the device. Never throws.
     */
    // ---- Settings → Recent problems: the last few failures, kept on the device (cleaned like reports).
    data class RecentProblem(val at: Long, val kind: String, val message: String, val count: Int)
    private const val RECENT_KEY = "recent_problems"
    private const val RECENT_MAX = 20
    private val recent = ArrayList<RecentProblem>()
    private var recentLoaded = false

    private fun loadRecent(c: Config?) {
        if (recentLoaded || c == null) return
        recentLoaded = true
        runCatching {
            val arr = JSONArray(c.store.get(RECENT_KEY) ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                recent += RecentProblem(o.optLong("at"), o.optString("kind"), o.optString("message"), o.optInt("count", 1))
            }
        }
    }

    private fun rememberProblem(kind: String, message: String) = synchronized(lock) {
        loadRecent(config)
        val i = recent.indexOfFirst { it.kind == kind && it.message == message }
        val now = System.currentTimeMillis()
        // A repeat moves to the top with its count raised; a new one goes on top.
        val entry = if (i >= 0) recent.removeAt(i).let { it.copy(at = now, count = it.count + 1) } else RecentProblem(now, kind, clip(message, 300), 1)
        recent.add(0, entry)
        while (recent.size > RECENT_MAX) recent.removeAt(recent.size - 1)
        saveSoon()
    }

    /** Newest first. */
    fun recentProblems(): List<RecentProblem> = synchronized(lock) { loadRecent(config); recent.toList() }

    fun clearRecentProblems() {
        synchronized(lock) { recent.clear() }
        saveSoon()
    }

    fun report(kind: String, message: String, error: Throwable? = null, context: Map<String, Any?> = emptyMap()) {
        try {
            rememberProblem(kind, clip(scrubUrls(message.ifBlank { error?.toString() ?: "Unknown error" }), 2000))
            val c = config ?: return
            val text = clip(scrubUrls(message.ifBlank { error?.toString() ?: "Unknown error" }), 2000)
            val stack = error?.let { StringWriter().also { w -> it.printStackTrace(PrintWriter(w)) }.toString() }
            val print = fingerprint(kind, text, stack)
            var repeatQueued: Boolean? = null
            synchronized(lock) {
                seen[print]?.let { earlier ->
                    earlier.put("occurrences", (earlier.optInt("occurrences", 1) + 1).coerceAtMost(100_000))
                    repeatQueued = queue.contains(earlier)
                }
            }
            repeatQueued?.let {
                if (it) saveSoon()
                return
            }
            synchronized(lock) {
                if (sentThisSession >= MAX_PER_SESSION) return
                sentThisSession++
                val row = JSONObject()
                    .put("occurred_at", Instant.now().toString())
                    .put("app", APP)
                    .put("app_version", c.version)
                    .put("device", clip(c.device, 200))
                    .put("session_id", sessionId)
                    .put("kind", kind)
                    .put("message", text)
                    .put("fingerprint", print)
                    .put("occurrences", 1)
                if (stack != null) row.put("stack", clip(scrubUrls(stack), 20_000))
                if (context.isNotEmpty()) row.put("context", clean(context))
                seen[print] = row
                queue.add(row)
                while (queue.size > MAX_QUEUED) queue.removeAt(0)
            }
            // A crash is written before returning: the caller marks it as reported right after.
            if (kind == "crash") save() else saveSoon()
            schedule(if (kind == "crash") 1_000 else 5_000)
        } catch (_: Throwable) {
            // reporting must never break the app
        }
    }

    private fun schedule(delayMs: Long) {
        if (config == null) return
        synchronized(lock) {
            if (flushJob?.isActive == true) return
            flushJob = scope.launch {
                delay(delayMs)
                flush()
            }
        }
    }

    /** Sends what is queued. Never throws; reports that cannot be sent now stay queued. */
    suspend fun flush() {
        val c = config ?: return
        if (!c.url.startsWith("https://") || c.key.length < 20) return
        sending.withLock {
            val batch = synchronized(lock) { queue.take(25) }
            if (batch.isEmpty()) return
            val keep = withContext(Dispatchers.IO) {
                runCatching {
                    val token = runCatching { c.token() }.getOrNull()
                    val request = Request.Builder()
                        .url("${c.url}/rest/v1/app_errors")
                        .header("apikey", c.key)
                        .header("Authorization", "Bearer ${token ?: c.key}")
                        .header("Prefer", "return=minimal")
                        .post(JSONArray(batch).toString().toRequestBody(JSON_TYPE))
                        .build()
                    c.client.newCall(request).execute().use { r ->
                        // Sent, or refused for good (a 4xx other than an expired token or a busy
                        // server): drop them, so one bad report cannot block the rest forever.
                        !(r.isSuccessful || (r.code in 400..499 && r.code !in RETRY_CODES))
                    }
                }.getOrDefault(true)
            }
            if (!keep) synchronized(lock) { queue.removeAll(batch.toSet()) }
            save()
            if (synchronized(lock) { queue.isNotEmpty() }) schedule(if (keep) 30_000 else 1_000)
        }
    }

    /** For tests. */
    internal fun resetForTests() {
        synchronized(lock) {
            config = null
            queue.clear()
            seen.clear()
            sentThisSession = 0
            flushJob?.cancel()
            flushJob = null
            saveJob?.cancel()
            saveJob = null
            savePending = false
            recent.clear()
            recentLoaded = false
        }
    }
}

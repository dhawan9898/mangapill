package com.mangapill.app.data.scraper

import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.model.PageImage
import com.mangapill.app.data.model.SearchFilters
import com.mangapill.app.data.opds.OpdsAuthInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * [readable]: the message was written for the reader and may be shown as it is. A message copied from
 * the error underneath (a socket, a proxy) is not; ErrorText then says it in plain words.
 */
class ScraperException(message: String, cause: Throwable? = null, val readable: Boolean = cause == null) : IOException(message, cause)

/**
 * Base class for every provider. Subclasses only describe URLs and parsing; this class owns the
 * networking: a shared HTTP client, per-source throttling, retries, Cloudflare detection and
 * cancellation (a cancelled coroutine cancels the underlying HTTP call, so timeouts are real).
 */
abstract class BaseScraper {
    /**
     * False for catalogue-only sources (search, details and chapter lists, but no page images).
     * Their chapters are read from another source that has the same title (see ChapterMirror).
     */
    open val hostsPages: Boolean = true

    abstract val sourceId: String
    abstract val sourceName: String
    abstract val baseUrl: String

    /** Sources that could not be verified end-to-end are off by default and can be enabled in Settings. */
    open val isExperimental: Boolean = false

    /** Referer the source's image CDN expects (hotlink protection), or null if it needs none. */
    open val imageReferer: String? get() = "$baseUrl/"

    /** How long the page addresses [getChapterPages] returns stay valid. */
    open val pageUrlTtlMs: Long = 30 * 60_000L

    protected open val userAgent: String = DEFAULT_USER_AGENT
    protected open val maxRetries = 2
    protected open val minDelayBetweenRequestsMs = 250L

    private val gate = Mutex()
    private var lastRequestTimestamp = 0L

    /** The source asked for a pause (HTTP 429, Retry-After) until this time. */
    @Volatile private var busyUntil = 0L

    // ---- Capabilities -------------------------------------------------------------------------

    /** Whether [search] honours every filter in [filters]. Unsupported sources are skipped. */
    open fun supports(filters: SearchFilters): Boolean = !filters.hasFilters

    open val supportsHiddenGems: Boolean = false

    // ---- Source API -----------------------------------------------------------------------------

    abstract suspend fun search(filters: SearchFilters): List<Manga>
    /**
     * Page [page] (from 1) of [search]; empty once there is nothing further. A source that hands over
     * everything at once keeps this default.
     */
    open suspend fun searchPage(filters: SearchFilters, page: Int): List<Manga> =
        if (page <= 1) search(filters) else emptyList()

    abstract suspend fun getPopular(): List<Manga>
    abstract suspend fun getLatestUpdates(): List<Manga>
    abstract suspend fun getMangaDetails(sourceMangaId: String): Manga
    abstract suspend fun getChapterList(sourceMangaId: String): List<Chapter>
    abstract suspend fun getChapterPages(sourceChapterId: String): List<PageImage>

    /** Highly rated titles that are not in the mainstream lists. */
    open suspend fun getHiddenGems(): List<Manga> = emptyList()

    // ---- Networking -----------------------------------------------------------------------------

    private suspend fun throttle() {
        gate.withLock {
            val wait = minDelayBetweenRequestsMs - (System.currentTimeMillis() - lastRequestTimestamp)
            if (wait > 0) delay(wait)
            lastRequestTimestamp = System.currentTimeMillis()
        }
    }

    protected fun absolute(url: String): String = when {
        url.startsWith("http://") || url.startsWith("https://") -> url
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> "$baseUrl$url"
        else -> "$baseUrl/$url"
    }

    /**
     * GET (or POST when [form] is given) [url] and return the body. Transient failures are retried;
     * 4xx responses (other than 429) fail immediately.
     */
    protected suspend fun fetchText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        form: Map<String, String>? = null,
        /** A page past the last one of a list: 404 is its end, not a failure. */
        missingIsEmpty: Boolean = false
    ): String {
        val fullUrl = absolute(url)
        // A malformed address (a scraped href, a typo in an OPDS server URL) makes OkHttp throw
        // IllegalArgumentException, which is not an IOException: fail like any other bad request.
        if (fullUrl.toHttpUrlOrNull() == null) throw ScraperException("$sourceName: invalid address")
        var lastError: Exception? = null
        var attempt = 0
        var attemptsAllowed = maxRetries

        while (attempt < attemptsAllowed) {
            attempt++
            val pause = busyUntil - System.currentTimeMillis()
            if (pause > MAX_BUSY_WAIT_MS) {
                lastError = lastError ?: HttpFailure(429, "$sourceName returned HTTP 429")
                break
            }
            if (pause > 0) delay(pause)
            throttle()
            try {
                val builder = Request.Builder()
                    .url(fullUrl)
                    .header("User-Agent", userAgent)
                    .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", "$baseUrl/")
                headers.forEach { (k, v) -> builder.header(k, v) }
                if (form != null) {
                    builder.post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())
                    builder.header("X-Requested-With", "XMLHttpRequest")
                }

                val reply = sharedClient.newCall(builder.build()).reply(sourceName)
                val code = reply.code
                val body = reply.body
                if (code !in 200..299) {
                    val blocked = (code == 403 || code == 503) &&
                        (body.contains("Just a moment", true) || body.contains("cf-chl", true))
                    throw HttpFailure(
                        code,
                        if (blocked) "$sourceName is protected by Cloudflare and blocked the request"
                        else "$sourceName returned HTTP $code",
                        reply.retryAfter
                    )
                }
                return body
            } catch (e: HttpFailure) {
                lastError = e
                if (e.code == 404 && missingIsEmpty) return ""
                if (e.code in 400..499 && e.code != 429) {
                    com.mangapill.app.data.ErrorReporter.report(
                        "source", "$sourceName: ${e.message ?: "HTTP ${e.code}"}", e, mapOf("source" to sourceId, "url" to fullUrl, "status" to e.code)
                    )
                    throw ScraperException(e.message ?: "HTTP ${e.code}", e)
                }
                val asked = retryAfterMs(e.retryAfter, System.currentTimeMillis())
                if (e.code == 429 || asked != null) {
                    // Wait as long as the source asks, or longer each time when it does not say. The
                    // pause holds for every request to this source, not only this one.
                    attemptsAllowed = maxOf(maxRetries, BUSY_ATTEMPTS)
                    busyUntil = System.currentTimeMillis() + (asked ?: (BUSY_BACKOFF_MS * attempt * attempt))
                    continue
                }
            } catch (e: ScraperException) {
                // Too large: asking again would bring the same.
                com.mangapill.app.data.ErrorReporter.report(
                    "source", e.message.orEmpty(), e, mapOf("source" to sourceId, "url" to fullUrl)
                )
                throw e
            } catch (e: IOException) {
                lastError = e
            }
            if (attempt < attemptsAllowed) delay(600L * attempt)
        }
        com.mangapill.app.data.ErrorReporter.report(
            "source", "$sourceName: ${lastError?.message ?: "request failed"}", lastError, mapOf("source" to sourceId, "url" to fullUrl, "attempts" to attempt)
        )
        throw ScraperException(lastError?.message ?: "$sourceName could not be reached", lastError, readable = false)
    }

    private class TitlePage {
        val lock = Mutex()
        var html: String? = null
        var at = 0L
    }

    private val titlePages = object : LinkedHashMap<String, TitlePage>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TitlePage>?) = size > 8
    }

    /**
     * A title's own page. Most sites put the details and the chapter list on the same page, and the app
     * asks for both at once: the second request waits for the first and uses its answer.
     */
    protected suspend fun fetchTitlePage(url: String): Document {
        val fullUrl = absolute(url)
        val page = synchronized(titlePages) { titlePages.getOrPut(fullUrl) { TitlePage() } }
        val html = page.lock.withLock {
            page.html?.takeIf { System.currentTimeMillis() - page.at < TITLE_PAGE_TTL_MS }
                ?: fetchText(fullUrl).also { page.html = it; page.at = System.currentTimeMillis() }
        }
        return withContext(Dispatchers.Default) { Jsoup.parse(html, fullUrl) }
    }

    protected suspend fun fetchDocument(url: String, form: Map<String, String>? = null, missingIsEmpty: Boolean = false): Document {
        val fullUrl = absolute(url)
        val html = fetchText(fullUrl, form = form, missingIsEmpty = missingIsEmpty)
        // Parse against the real URL so relative links resolve correctly even on other domains.
        return withContext(Dispatchers.Default) { Jsoup.parse(html, fullUrl) }
    }

    // ---- Parsing helpers ------------------------------------------------------------------------

    /** Best image URL of an <img>, handling lazy-loading attributes, srcset and relative URLs. */
    protected fun Element.imageSrc(): String {
        for (attr in IMAGE_ATTRS) {
            val raw = attr(attr).trim()
            if (raw.isEmpty() || raw.startsWith("data:")) continue
            return absUrl(attr).ifEmpty { absolute(raw) }
        }
        val srcset = attr("data-srcset").ifBlank { attr("srcset") }.trim()
        if (srcset.isNotEmpty()) {
            val first = srcset.split(",").first().trim().substringBefore(" ")
            if (first.isNotEmpty() && !first.startsWith("data:")) return absolute(first)
        }
        return ""
    }

    protected fun prettifySlug(id: String): String =
        id.trimEnd('/').substringAfterLast('/').split('-', '_').filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    private class HttpFailure(val code: Int, message: String, val retryAfter: String? = null) : IOException(message)

    private class Reply(val code: Int, val body: String, val retryAfter: String?)

    private class MemoryCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, List<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val kept = store[url.host].orEmpty().filter { old -> cookies.none { it.name == old.name } }
            store[url.host] = kept + cookies
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            return store[url.host].orEmpty().filter { it.expiresAt > now }
        }
    }

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Mobile Safari/537.36"

        /** Sent to hosts that turn away browser User-Agents coming from something that is not a browser. */
        const val APP_USER_AGENT = "MangapillApp/1.0 (Android)"

        /**
         * User-Agent for an image request to [host]. Most CDNs want a browser one; MangaDex answers a
         * browser User-Agent with a redirect to its bot challenge page, so its hosts get the app's own.
         */
        fun imageUserAgent(host: String): String {
            val h = host.lowercase()
            val mangaDex = h == "mangadex.org" || h.endsWith(".mangadex.org") || h.endsWith(".mangadex.network")
            return if (mangaDex) APP_USER_AGENT else DEFAULT_USER_AGENT
        }

        /** A source that asks for a longer pause than this fails at once instead of holding the screen. */
        private const val MAX_BUSY_WAIT_MS = 8_000L
        private const val BUSY_BACKOFF_MS = 1_500L
        private const val BUSY_ATTEMPTS = 3
        private const val MAX_RETRY_AFTER_MS = 10 * 60_000L
        private const val TITLE_PAGE_TTL_MS = 15_000L

        /** No page or feed comes near this; more would only run the phone out of memory. */
        internal const val MAX_BODY_BYTES = 20L * 1024 * 1024

        /** A Retry-After header (seconds, or an HTTP date) as milliseconds from [now]; null when absent or unreadable. */
        internal fun retryAfterMs(header: String?, now: Long): Long? {
            val text = header?.trim().orEmpty()
            if (text.isEmpty()) return null
            val ms = text.toLongOrNull()?.takeIf { it < Long.MAX_VALUE / 1000 }?.times(1000)
                ?: runCatching {
                    java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now
                }.getOrNull()
                ?: return null
            return ms.coerceIn(0L, MAX_RETRY_AFTER_MS)
        }

        private val IMAGE_ATTRS = listOf("data-src", "data-lazy-src", "data-original", "data-cfsrc", "src")

        /** One client for all sources so connections and DNS are shared. */
        val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .cookieJar(MemoryCookieJar())
                .addInterceptor(OpdsAuthInterceptor)
                .build()
        }

        /**
         * Sends the call and reads the whole answer on OkHttp's thread, so that cancelling the
         * coroutine stops a body still arriving, and the response is always closed.
         */
        private suspend fun Call.reply(sourceName: String): Reply = suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { cancel() } }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = runCatching {
                        response.use { Reply(it.code, it.text(sourceName), it.header("Retry-After")) }
                    }
                    if (cont.isActive) cont.resumeWith(reply)
                }
            })
        }

        /** The body as text, refused past [MAX_BODY_BYTES] (counted after decompression). */
        private fun Response.text(sourceName: String): String {
            val body = body ?: return ""
            if (body.source().request(MAX_BODY_BYTES + 1)) {
                throw ScraperException("$sourceName sent a response that is too large")
            }
            return body.string()
        }
    }
}

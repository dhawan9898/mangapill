package com.mangapill.app.data.opds

import com.mangapill.app.data.SecretBox
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A user-configured OPDS catalog: a self-hosted comic server (Komga, Kavita, Suwayomi, Stump, Codex,
 * Calibre-Web, Ubooquity...) or any public catalog. The URL is the catalog root feed.
 */
data class OpdsServer(
    val id: String,
    val name: String,
    val url: String,
    val username: String = "",
    val password: String = "",
    /**
     * The address the ids of this server's titles are written with, when it is not [url]: the server
     * was removed and added again with a new key, and its history and downloads go by the old one.
     */
    val idUrl: String = ""
) {
    val sourceId: String get() = SOURCE_PREFIX + id

    val hasCredentials: Boolean get() = username.isNotEmpty()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("url", url)
        .put("username", username).put("password", SecretBox.seal(password))
        .apply { if (idUrl.isNotEmpty()) put("idUrl", idUrl) }

    /** An address as it is written in ids. */
    fun toId(address: String): String = swapRoot(address, url, idUrl)

    /** An address taken from an id, as the server is reached now. */
    fun fromId(address: String): String = swapRoot(address, idUrl, url)

    private fun swapRoot(address: String, from: String, to: String): String {
        val old = from.trimEnd('/')
        if (idUrl.isEmpty() || !address.startsWith(old)) return address
        val rest = address.substring(old.length)
        return if (rest.isEmpty() || rest[0] in "/?") to.trimEnd('/') + rest else address
    }

    /** Same server and catalog, whatever the key in the address. */
    fun sameCatalog(other: String): Boolean =
        PersonalUrls.host(url) == PersonalUrls.host(other) && url.substringAfter("://").substringBefore('/') == other.substringAfter("://").substringBefore('/') &&
            shape(url) == shape(other)

    private fun shape(address: String) = PersonalUrls.conceal(address).replace(Regex("""\{#[0-9a-f]+\}"""), "{key}").trimEnd('/')

    companion object {
        const val SOURCE_PREFIX = "opds-"

        fun fromJson(o: JSONObject) = OpdsServer(
            id = o.getString("id"),
            name = o.optString("name"),
            url = o.getString("url"),
            username = o.optString("username"),
            password = SecretBox.open(o.optString("password")),
            idUrl = o.optString("idUrl")
        )

        fun listToJson(list: List<OpdsServer>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String?): List<OpdsServer> {
            if (text.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(text)
                // A damaged entry is skipped; the other servers stay.
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o -> runCatching { fromJson(o) }.getOrNull() } }
            }.getOrDefault(emptyList())
        }

        /** Adds a scheme when the user typed a bare host, and drops trailing whitespace. */
        fun normalizeUrl(raw: String): String {
            val t = raw.trim()
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
        }
    }
}

/**
 * Adds HTTP Basic credentials to requests aimed at a configured server, and only to those: the
 * header is attached when scheme, host and port match the server's catalog URL, so credentials never
 * leak to a CDN or any other site. Installed on the shared client, so the image loader (covers and
 * streamed pages) authenticates the same way as the provider.
 */
object OpdsAuthInterceptor : Interceptor {
    private class Origin(val scheme: String, val host: String, val port: Int, val header: String)

    private val origins = CopyOnWriteArrayList<Origin>()

    fun update(servers: List<OpdsServer>) {
        val next = servers.filter { it.hasCredentials }.mapNotNull { s ->
            val url = s.url.toHttpUrlOrNull() ?: return@mapNotNull null
            Origin(url.scheme, url.host, url.port, Credentials.basic(s.username, s.password, Charsets.UTF_8))
        }
        origins.clear()
        origins.addAll(next)
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("Authorization") != null || origins.isEmpty()) return chain.proceed(request)
        val url = request.url
        val match = origins.firstOrNull { it.scheme == url.scheme && it.host == url.host && it.port == url.port }
            ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("Authorization", match.header).build())
    }
}

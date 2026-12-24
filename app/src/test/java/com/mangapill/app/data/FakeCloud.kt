package com.mangapill.app.data

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject

/**
 * A stand-in for the Supabase endpoints the app uses, with PostgREST's rules for conditional writes:
 * a PATCH changes only the rows its filters match and returns them, and an insert that ignores
 * duplicates returns only what it inserted. The user id is the part of the email before the "@".
 */
class FakeCloud : Interceptor {
    class Stored(val data: Any, val updatedAt: String?)

    val rows = LinkedHashMap<Pair<String, String>, Stored>()
    val calls = ArrayList<String>()
    /** Runs once, right after the next download of the rows: another device getting in between. */
    var afterPull: (() -> Unit)? = null
    /** Runs once, when the first row is uploaded: the reader turning a page meanwhile. */
    var onUpload: (() -> Unit)? = null
    var onRefresh: (() -> Unit)? = null
    var expiresIn = 3600
    /** A kind of row the server's rules do not allow. */
    var refusedKind: String? = null
    private var refresh = ""
    private var logins = 0
    private var writes = 0

    fun data(user: String, kind: String): Any? = rows[user to kind]?.data
    fun put(user: String, kind: String, data: Any, updatedAt: String? = stamp()) { rows[user to kind] = Stored(data, updatedAt) }
    private fun stamp() = "2026-12-23T10:00:00.%06d+00:00".format(++writes)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val path = url.encodedPath
        calls += "${request.method} $path"
        val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
        fun answer(code: Int, text: String) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
            .message("x").body(text.toResponseBody("application/json".toMediaType())).build()
        fun session(user: String): String {
            refresh = "$user-refresh-${++logins}"
            return """{"access_token":"$user","refresh_token":"$refresh","expires_in":$expiresIn,"user":{"id":"$user","email":"$user@b.c"}}"""
        }
        if (path == "/rest/v1/user_data" && request.method != "GET") onUpload?.also { onUpload = null }?.invoke()
        val user = request.header("Authorization").orEmpty().removePrefix("Bearer ")
        fun filter(name: String, actual: String?): Boolean = when (val f = url.queryParameter(name)) {
            null -> true
            "is.null" -> actual == null
            else -> f == "eq.$actual"
        }
        return when {
            path == "/auth/v1/token" && url.queryParameter("grant_type") == "refresh_token" -> {
                val used = JSONObject(body).getString("refresh_token")
                if (used != refresh) answer(400, """{"msg":"Invalid Refresh Token: Already Used"}""")
                else session(used.substringBefore("-refresh")).let { s -> onRefresh?.also { onRefresh = null }?.invoke(); answer(200, s) }
            }
            path == "/auth/v1/token" ->
                if (body.contains("\"wrong\"")) answer(400, """{"msg":"Invalid login credentials"}""")
                else answer(200, session(JSONObject(body).getString("email").substringBefore('@')))
            path == "/auth/v1/signup" ->
                // An already confirmed email gets an obfuscated user without identities and no email.
                if (body.contains("taken@b.c")) answer(200, """{"id":"fake","email":"taken@b.c","identities":[]}""")
                else answer(200, """{"id":"new","email":"new@b.c","identities":[{"provider":"email"}]}""")
            path == "/auth/v1/logout" -> answer(204, "")
            path == "/rest/v1/user_data" && request.method == "GET" -> {
                val mine = rows.filterKeys { it.first == user }
                val text = JSONArray(mine.map { (k, v) ->
                    JSONObject().put("kind", k.second).put("data", v.data).put("updated_at", v.updatedAt ?: JSONObject.NULL)
                }).toString()
                afterPull?.also { afterPull = null }?.invoke()
                answer(200, text)
            }
            path == "/rest/v1/user_data" && request.method == "PATCH" -> {
                val matched = rows.filter { (k, v) -> filter("user_id", k.first) && k.first == user && filter("kind", k.second) && filter("updated_at", v.updatedAt) }.keys.toList()
                matched.forEach { put(it.first, it.second, JSONObject(body).get("data")) }
                answer(200, JSONArray(matched.map { JSONObject().put("kind", it.second) }).toString())
            }
            path == "/rest/v1/user_data" -> {
                val posted = JSONArray(body)
                if ((0 until posted.length()).any { posted.getJSONObject(it).getString("kind") == refusedKind }) {
                    return answer(403, """{"message":"new row violates row-level security policy"}""")
                }
                val ignore = request.header("Prefer").orEmpty().contains("ignore-duplicates")
                val added = (0 until posted.length()).map { posted.getJSONObject(it) }
                    .filter { !ignore || (user to it.getString("kind")) !in rows }
                added.forEach { put(user, it.getString("kind"), it.get("data")) }
                answer(201, JSONArray(added.map { JSONObject().put("kind", it.getString("kind")) }).toString())
            }
            else -> answer(404, "{}")
        }
    }
}

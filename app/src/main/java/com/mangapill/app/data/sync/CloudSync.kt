package com.mangapill.app.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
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
import java.io.IOException
import java.net.URLEncoder

data class CloudStatus(
    /** False when the app was built without a sync server: the account section stays hidden. */
    val configured: Boolean,
    val email: String? = null,
    val syncing: Boolean = false,
    val lastSyncedAt: Long? = null,
    val error: String? = null,
    /**
     * The library on this device was synced with another account: nothing is synced until the reader
     * says what to do with it ([CloudSync.resolveAccountChange]) or signs out.
     */
    val otherAccountsLibrary: Boolean = false
)

/** What happens to the library on this device when a different account signs in. */
enum class AccountChange {
    /** Combine it with the new account's library. */
    MERGE,
    /** Put the new account's library in its place. */
    REPLACE
}

/** Where the session and the last synced state are kept (SharedPreferences in the app). */
interface KeyValueStore {
    fun get(key: String): String?
    fun set(key: String, value: String?)
}

/** [forPeople]: the message says what the reader should do; otherwise it is the server's technical one. */
class CloudException(message: String, val status: Int = 0, val forPeople: Boolean = status == 0) : IOException(message)

/**
 * Sign-in and sync of reading history, My List and settings between devices.
 *
 * The data lives in one Supabase table shared with AniStream and CineStream: a row per user, app
 * and collection, holding that collection as JSON. Row-level security lets a signed-in user reach
 * only their own rows, so the project's public key can ship in the app. A sync is pull -> merge
 * (see [CloudMerge]) -> push. A row is only pushed over the version that was pulled: when another
 * device got in between, the sync starts over with what that device wrote. Nothing here throws into the app: a failed sync leaves local data as
 * it was, shows in [status] and is retried on the next trigger.
 */
class CloudSync(
    url: String,
    private val publicKey: String,
    private val app: String,
    private val collections: Map<String, CollectionSpec>,
    private val store: KeyValueStore,
    private val client: OkHttpClient,
    /** The app's current data, one entry per collection. */
    private val read: suspend () -> Map<String, Any?>,
    /** Replaces the app's data with the merged result. */
    private val write: suspend (Map<String, Any?>) -> Unit,
    /** Brings a collection stored by an older version (in the cloud, or as the last synced state) into today's form. */
    private val upgrade: (kind: String, data: Any?) -> Any? = { _, data -> data },
    /** Collections the rest does not depend on: a server that refuses one still syncs the others. */
    private val optional: Set<String> = emptySet()
) {
    private val base = url.trimEnd('/')
    private val configured = base.startsWith("https://") && publicKey.length > 20
    private val scope = com.mangapill.app.data.appScope("sync", kotlinx.coroutines.Dispatchers.Default)
    private val lock = Mutex()
    /** The wait before a scheduled sync. */
    private var pending: Job? = null
    /** Scheduled syncs whose wait is over. Only signing out cancels these: see [schedule]. */
    private val running = SupervisorJob(scope.coroutineContext[Job])
    @Volatile private var applying = false

    private class Session(val accessToken: String, val refreshToken: String, val expiresAt: Long, val userId: String, val email: String)

    @Volatile private var session: Session? = loadSession()

    private val _status = MutableStateFlow(
        CloudStatus(configured, email = session?.email, lastSyncedAt = store.get(SYNCED)?.toLongOrNull(), otherAccountsLibrary = store.get(ASKING) != null)
    )

    init {
        // Signed in before owners were remembered: the library belongs to that account.
        if (store.get(OWNER) == null && store.get(SYNCED) != null) session?.let { store.set(OWNER, it.userId) }
    }
    val status: StateFlow<CloudStatus> = _status

    /** The signed-in user's token while it is valid (error reports carry the account); else null. */
    fun accessToken(): String? = session?.takeIf { it.expiresAt - System.currentTimeMillis() > 30_000 }?.accessToken

    // ---- HTTP ---------------------------------------------------------------------------------

    private suspend fun request(
        path: String, method: String = "GET", body: Any? = null, token: String? = null, prefer: String? = null
    ): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(base + path)
            .header("apikey", publicKey)
            .header("Authorization", "Bearer ${token ?: publicKey}")
        if (prefer != null) builder.header("Prefer", prefer)
        val payload = body?.toString()?.toRequestBody(JSON_TYPE)
        builder.method(method, payload ?: if (method == "POST") "".toRequestBody(JSON_TYPE) else null)
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val o = runCatching { JSONObject(text) }.getOrNull()
                val message = listOf("msg", "error_description", "message", "error")
                    .firstNotNullOfOrNull { k -> o?.optString(k, "")?.takeIf { it.isNotBlank() } }
                throw CloudException(
                    message ?: "Request failed (HTTP ${response.code})", response.code,
                    forPeople = message != null && response.code in 400..428 && path.startsWith("/auth/")
                )
            }
            text
        }
    }

    // ---- session ------------------------------------------------------------------------------

    private fun loadSession(): Session? = runCatching {
        val o = JSONObject(store.get(SESSION) ?: return null)
        Session(o.getString("access"), o.getString("refresh"), o.getLong("expires"), o.getString("user"), o.optString("email"))
    }.getOrNull()

    private fun adopt(response: String): Session? {
        val o = runCatching { JSONObject(response) }.getOrNull() ?: return null
        val user = o.optJSONObject("user")
        val access = o.optString("access_token")
        val refresh = o.optString("refresh_token")
        val userId = user?.optString("id").orEmpty()
        if (access.isEmpty() || refresh.isEmpty() || userId.isEmpty()) return null
        val next = Session(access, refresh, System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000, userId, user?.optString("email").orEmpty())
        session = next
        store.set(
            SESSION,
            JSONObject().put("access", next.accessToken).put("refresh", next.refreshToken)
                .put("expires", next.expiresAt).put("user", next.userId).put("email", next.email).toString()
        )
        _status.update { it.copy(email = next.email, error = null) }
        return next
    }

    private fun forget() {
        session = null
        store.set(SESSION, null)
        store.set(BASE, null)
        store.set(SYNCED, null)
        store.set(ASKING, null)
        store.set(REPLACING, null)
        _status.update { it.copy(email = null, lastSyncedAt = null, syncing = false, otherAccountsLibrary = false) }
    }

    /** A token good for the next request, refreshed when it is about to run out. */
    private suspend fun token(): String? {
        val current = session ?: return null
        if (current.expiresAt - System.currentTimeMillis() > 60_000) return current.accessToken
        try {
            val body = JSONObject().put("refresh_token", current.refreshToken)
            val response = request("/auth/v1/token?grant_type=refresh_token", "POST", body)
            // Signed out (or in as someone else) while waiting: the answer is for a session that is over.
            if (session !== current) return null
            return adopt(response)?.accessToken
        } catch (e: CloudException) {
            if (session !== current) return null
            // The refresh token was revoked or expired: signed out. Anything else: try again later.
            if (e.status == 400 || e.status == 401 || e.status == 403) {
                forget()
                throw CloudException("You were signed out. Sign in again to keep syncing.")
            }
            throw e
        }
    }

    // ---- sync ---------------------------------------------------------------------------------

    private class Row(val data: Any?, val updatedAt: String?)

    private suspend fun pull(bearer: String): Map<String, Row> {
        val rows = JSONArray(request("/rest/v1/user_data?app=eq.${enc(app)}&select=kind,data,updated_at", token = bearer))
        val out = HashMap<String, Row>()
        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { row ->
            out[row.optString("kind")] = Row(row.opt("data"), if (row.isNull("updated_at")) null else row.optString("updated_at"))
        }
        return out
    }

    /**
     * Writes [changed], each row only if it is still the one in [remote]. False: another device wrote
     * one of them since it was read. The rows written before that stay; merging again covers them.
     */
    private suspend fun push(changed: Map<String, Any?>, remote: Map<String, Row>, userId: String, bearer: String, refused: MutableSet<String>): Boolean {
        for ((kind, value) in changed) {
            val row = remote[kind]
            // Nothing to say and no row yet: none is made.
            if (kind in optional && row == null && (value as? JSONArray)?.length() == 0) continue
            val written = try {
                upload(kind, value, row, userId, bearer)
            } catch (e: CloudException) {
                if (kind !in optional || e.status !in 400..499 || e.status == 401 || e.status == 429) throw e
                com.mangapill.app.data.ErrorReporter.report("sync", "The server refused $kind: ${e.message}", e)
                refused += kind
                continue
            }
            if ((runCatching { JSONArray(written).length() }.getOrDefault(0)) == 0) return false
        }
        return true
    }

    private suspend fun upload(kind: String, value: Any?, row: Row?, userId: String, bearer: String): String {
        val answer = "return=representation"
        val now = java.time.Instant.now().toString()
        if (row == null) {
            val body = JSONArray().put(JSONObject().put("user_id", userId).put("app", app).put("kind", kind).put("data", value).put("updated_at", now))
            return request("/rest/v1/user_data?on_conflict=user_id,app,kind&select=kind", "POST", body, bearer, "resolution=ignore-duplicates,$answer")
        }
        val version = row.updatedAt?.let { "eq.${enc(it)}" } ?: "is.null"
        return request(
            "/rest/v1/user_data?user_id=eq.${enc(userId)}&app=eq.${enc(app)}&kind=eq.${enc(kind)}&updated_at=$version&select=kind",
            "PATCH", JSONObject().put("data", value).put("updated_at", now), bearer, answer
        )
    }

    private fun enc(text: String): String = URLEncoder.encode(text, "UTF-8")

    private suspend fun runSync() {
        val bearer = token() ?: return
        val userId = session?.userId ?: return
        // The reader chose to put this account's library in place of the one on the device.
        val replacing = store.get(REPLACING) == userId
        val known = runCatching { JSONObject(store.get(BASE) ?: "{}") }.getOrNull()
        val baseState = known?.takeIf { it.optString("user") == userId }?.optJSONObject("state") ?: JSONObject()

        var local: Map<String, Any?>
        var merged: Map<String, Any?>
        var attempt = 0
        val refused = HashSet<String>()
        while (true) {
            val remote = pull(bearer)
            local = read().let { data ->
                if (!replacing) data else data.mapValues { (kind, value) ->
                    when (collections[kind]) {
                        is CollectionSpec.Records -> JSONArray()
                        is CollectionSpec.Lookup -> JSONObject()
                        else -> value
                    }
                }
            }
            merged = collections.entries.associate { (kind, spec) ->
                kind to CloudMerge.merge(spec, upgrade(kind, baseState.opt(kind)), local[kind], upgrade(kind, remote[kind]?.data))
            }
            // Compared with the row as it is stored, so one an older version wrote is rewritten.
            val changed = merged.filter { (kind, value) -> value != null && CloudMerge.canonical(value) != CloudMerge.canonical(remote[kind]?.data) }
            if (push(changed, remote, userId, bearer, refused)) break
            if (++attempt >= MAX_ATTEMPTS) throw CloudException("Another device is syncing right now. This one will try again soon.")
            delay(150L * attempt + kotlin.random.Random.nextLong(200))
        }

        // Signed out or switched account meanwhile: this is no longer what the device should hold.
        if (session?.userId != userId) return
        // What was read here while the upload ran is merged in rather than overwritten.
        val current = read()
        val result = if (replacing) merged else merged.mapValues { (kind, value) ->
            if (CloudMerge.canonical(current[kind]) == CloudMerge.canonical(local[kind])) value
            else CloudMerge.merge(collections.getValue(kind), local[kind], current[kind], value)
        }
        if (result.any { (kind, value) -> CloudMerge.canonical(value) != CloudMerge.canonical(current[kind]) }) {
            applying = true
            try { write(result) } finally { applying = false }
        }
        val state = JSONObject()
        // What the server refused was never agreed on.
        for ((kind, value) in merged) if (value != null && kind !in refused) state.put(kind, value)
        // Signed out while it was written: nothing was agreed on for whoever signs in next.
        if (session?.userId != userId) return
        store.set(BASE, JSONObject().put("user", userId).put("state", state).toString())
        store.set(OWNER, userId)
        store.set(REPLACING, null)
        val at = System.currentTimeMillis()
        store.set(SYNCED, at.toString())
        _status.update { it.copy(lastSyncedAt = at, error = null) }
    }

    /** Syncs now and returns when done. Never throws: a failure shows in [status]. */
    suspend fun syncNow() {
        if (!configured || session == null) return
        lock.withLock {
            val userId = session?.userId ?: return
            if (store.get(ASKING) != null) return
            _status.update { it.copy(syncing = true) }
            try {
                if (!mustAsk(userId)) runSync()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _status.update { it.copy(error = com.mangapill.app.data.ErrorText.describeSync(e)) }
                com.mangapill.app.data.ErrorReporter.report("sync", e.message ?: "Sync failed", e)
            } finally {
                _status.update { it.copy(syncing = false) }
            }
        }
    }

    /** Call when local data changed: syncs a few seconds later, once, however many changes arrive. */
    fun schedule(delayMs: Long = DEBOUNCE_MS) {
        if (!configured || session == null || applying || store.get(ASKING) != null) return
        pending?.cancel()
        pending = scope.launch {
            delay(delayMs)
            // A job of its own: a later change cancels only a wait. A sync cut off between the upload
            // and saving BASE would later bring back titles removed since.
            scope.launch(running) { syncNow() }
        }
    }

    // ---- account ------------------------------------------------------------------------------

    /**
     * Under [lock]. True, and nothing may be synced, when the library here is another account's and the
     * reader has not said what to do with it. Every sync asks this: the sign-in's own check may have
     * failed, or the app may have been closed right after it.
     */
    private suspend fun mustAsk(userId: String): Boolean {
        val owner = store.get(OWNER)
        if (owner == null || owner == userId || store.get(REPLACING) == userId) return false
        val foreign = read().any { (kind, value) ->
            when (collections[kind]) {
                is CollectionSpec.Records -> (value as? JSONArray)?.length() ?: 0
                is CollectionSpec.Lookup -> (value as? JSONObject)?.length() ?: 0
                else -> 0
            } > 0
        }
        // Signed out or switched while reading.
        if (session?.userId != userId) return true
        if (foreign) {
            store.set(ASKING, userId)
            _status.update { it.copy(otherAccountsLibrary = true) }
        } else {
            // Nothing here to mix up: from now on the library is this account's.
            store.set(OWNER, userId)
        }
        return foreign
    }

    /** After a sign-in: whatever was chosen before no longer counts; then syncs, or asks first. */
    private suspend fun begin() {
        lock.withLock {
            store.set(ASKING, null)
            store.set(REPLACING, null)
            _status.update { it.copy(otherAccountsLibrary = false) }
        }
        syncNow()
    }

    /** The answer to [CloudStatus.otherAccountsLibrary]; syncs right after. */
    suspend fun resolveAccountChange(choice: AccountChange) {
        lock.withLock {
            val userId = store.get(ASKING) ?: return
            if (choice == AccountChange.REPLACE) store.set(REPLACING, userId) else store.set(OWNER, userId)
            store.set(ASKING, null)
            _status.update { it.copy(otherAccountsLibrary = false) }
        }
        syncNow()
    }

    /** Throws [CloudException] with a message for the user when the sign-in is refused. */
    suspend fun signIn(email: String, password: String) {
        val body = JSONObject().put("email", email.trim()).put("password", password)
        adopt(request("/auth/v1/token?grant_type=password", "POST", body)) ?: throw CloudException("Sign-in failed. Try again.")
        begin()
    }

    /** Creates the account. True: a confirmation email was sent; sign in after opening it. */
    suspend fun signUp(email: String, password: String): Boolean {
        val body = JSONObject().put("email", email.trim()).put("password", password)
        val response = request("/auth/v1/signup", "POST", body)
        // For an email that already has a confirmed account Supabase answers like a new sign-up but
        // sends no email (so nobody can probe which addresses are registered); the only sign is a
        // user without identities. Waiting for a code then never ends: say what to do instead.
        val json = runCatching { JSONObject(response) }.getOrNull()
        val identities = json?.optJSONObject("user")?.optJSONArray("identities") ?: json?.optJSONArray("identities")
        if (identities != null && identities.length() == 0) {
            throw CloudException("This email already has an account. Sign in with its password instead.")
        }
        adopt(response) ?: return true
        begin()
        return false
    }

    suspend fun signOut() {
        val bearer = session?.accessToken
        pending?.cancel()
        running.cancelChildren()
        forget()
        if (bearer != null) runCatching { request("/auth/v1/logout", "POST", token = bearer) }
    }

    /** Verifies a 6-digit confirmation code from an email without opening a link. */
    suspend fun verifyOtp(email: String, token: String) {
        val cleanToken = token.trim()
        val bodySignup = JSONObject().put("type", "signup").put("email", email.trim()).put("token", cleanToken)
        val bodyEmail = JSONObject().put("type", "email").put("email", email.trim()).put("token", cleanToken)
        val res = try {
            request("/auth/v1/verify", "POST", bodySignup)
        } catch (_: Exception) {
            request("/auth/v1/verify", "POST", bodyEmail)
        }
        adopt(res) ?: throw CloudException("Verification failed. Invalid or expired code.")
        begin()
    }

    /** Resends the signup confirmation email / code. */
    suspend fun resendOtp(email: String) {
        val body = JSONObject().put("type", "signup").put("email", email.trim())
        request("/auth/v1/resend", "POST", body)
    }

    companion object {
        /** Holds the tokens: a store should keep this entry encrypted. */
        const val SESSION = "cloud_session"
        private const val BASE = "cloud_base"
        private const val SYNCED = "cloud_synced_at"
        private const val DEBOUNCE_MS = 4_000L
        /** The account the library on this device was last synced with; kept after signing out. */
        private const val OWNER = "cloud_owner"
        /** The account waiting for an answer about another account's library. */
        private const val ASKING = "cloud_asking"
        /** The account whose library is to replace the one on this device. */
        private const val REPLACING = "cloud_replacing"
        private const val MAX_ATTEMPTS = 5
        private val JSON_TYPE = "application/json".toMediaType()
    }
}

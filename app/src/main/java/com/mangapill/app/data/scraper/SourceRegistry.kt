package com.mangapill.app.data.scraper

import com.mangapill.app.data.opds.OpdsAuthInterceptor
import com.mangapill.app.data.opds.OpdsServer
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Every provider the app knows about: the built-in sites plus the OPDS servers the user added. */
object SourceRegistry {
    /** Built-in providers. Add new sources here. */
    val builtIn: List<BaseScraper> = listOf(
        MangapillScraper(),
        MangaDexScraper(),
        ComickScraper(),
        MangaKakalotScraper(),
        AsuraScansScraper(),
        ReaperScansScraper(),
        FlameComicsScraper(),
        ManhuaPlusScraper()
    )

    @Volatile
    private var opds: List<OpdsScraper> = emptyList()

    @Volatile
    private var byId: Map<String, BaseScraper> = builtIn.associateBy { it.sourceId }

    @Volatile
    private var local: BaseScraper? = null

    /** The reader's imported files ([LocalScraper]): found by id, but never among [all]. */
    fun setLocal(source: BaseScraper) {
        local = source
    }

    /** User catalogs first: they are the most reliable sources the app can have. */
    val all: List<BaseScraper> get() = opds + builtIn

    /** Replaces the OPDS providers; called by [com.mangapill.app.data.prefs.AppPrefs] whenever servers change. */
    fun setOpdsServers(servers: List<OpdsServer>) {
        // Keep existing instances (and their cached root feed) for servers that did not change.
        val current = opds.associateBy { it.server }
        opds = servers.map { current[it] ?: OpdsScraper(it) }
        byId = all.associateBy { it.sourceId }
        OpdsAuthInterceptor.update(servers)
        com.mangapill.app.data.ErrorReporter.personalHosts = servers.map { com.mangapill.app.data.opds.PersonalUrls.host(it.url) }.toSet()
    }

    /** Whether [url] is on one of the user's own OPDS servers (same scheme, host and port). */
    fun isOwnServer(url: HttpUrl): Boolean = opds.any {
        val own = it.server.url.toHttpUrlOrNull()
        own != null && own.scheme == url.scheme && own.host == url.host && own.port == url.port
    }

    operator fun get(id: String): BaseScraper? = if (id == LocalScraper.ID) local else byId[id]

    fun name(id: String): String = if (id == LocalScraper.ID) LocalScraper.NAME else byId[id]?.sourceName ?: id

    fun imageReferer(id: String): String? = byId[id]?.imageReferer
}

/**
 * Calls made by [client], without its overall time limit when they go to one of the user's own OPDS
 * servers: a large page from a home server over a slow link can take longer than any limit that suits
 * a public site. The connect and read timeouts still apply.
 */
class OwnServerCalls(private val client: OkHttpClient) : Call.Factory {
    private val untimed by lazy { client.newBuilder().callTimeout(0, TimeUnit.SECONDS).build() }

    override fun newCall(request: Request): Call =
        (if (SourceRegistry.isOwnServer(request.url)) untimed else client).newCall(request)
}

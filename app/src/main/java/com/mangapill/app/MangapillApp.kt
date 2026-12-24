package com.mangapill.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.mangapill.app.data.CrashLog
import com.mangapill.app.data.download.ChapterDownloads
import com.mangapill.app.data.download.DownloadSettings
import com.mangapill.app.data.download.DownloadWorker
import com.mangapill.app.data.imports.LocalLibrary
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.scraper.BaseScraper
import com.mangapill.app.data.scraper.OwnServerCalls
import com.mangapill.app.data.sync.CloudSync
import com.mangapill.app.data.sync.LibrarySync
import com.mangapill.app.data.update.AppUpdateCheck
import com.mangapill.app.data.updates.SeriesUpdates
import com.mangapill.app.data.updates.UpdateCheckWorker
import kotlinx.coroutines.launch

class MangapillApp : Application(), ImageLoaderFactory {

    /** Single repository for the process so caches survive activity recreation. */
    val repository: MangaRepository by lazy {
        // Downloads live in filesDir, not the cache: clearing the image cache must not remove them.
        val settings = DownloadSettings.get(this)
        lateinit var downloads: ChapterDownloads
        downloads = ChapterDownloads(
            filesDir.resolve("downloads"),
            // A fresh request with nothing running starts over, so it does not wait behind a back-off.
            onQueued = { asked -> DownloadWorker.schedule(this, settings, replace = asked && !downloads.isRunning(), keep = !asked) },
            online = settings::isOnline,
            allowed = settings::mayDownload
        )
        val db = AppDatabase.getInstance(this)
        MangaRepository(db, AppPrefs(this), downloads, LocalLibrary(filesDir.resolve("imported"), db))
    }

    /** Newer releases of the app itself. */
    val appUpdates: AppUpdateCheck by lazy {
        AppUpdateCheck(this, runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?")
    }

    /** New chapters of the series the reader follows. */
    val updates: SeriesUpdates by lazy { SeriesUpdates(AppDatabase.getInstance(this), repository) }

    /** The user's account: syncs reading progress, My List and settings between devices. */
    val cloud: CloudSync by lazy {
        LibrarySync.create(this, BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY, AppDatabase.getInstance(this), repository.prefs) { repository.onHistoryChanged?.invoke() }
            .also { sync -> repository.onLibraryChanged = { sync.schedule() } }
    }

    override fun onCreate() {
        super.onCreate()
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        CrashLog.install(filesDir, version)
        startErrorReporting(version)
        // Built now, not on first use: a saved download queue carries on as soon as the app starts.
        repository
        repository.onHistoryChanged = { ContinueReadingWidget.refresh(this) }
        refreshWidgetOnLeaving()
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        repository.isOnline = { runCatching { connectivity == null || connectivity.activeNetwork != null }.getOrDefault(true) }
        com.mangapill.app.data.appScope("cleanup").launch { repository.removeOldTitles() }
        com.mangapill.app.data.appScope("imported").launch { repository.local?.reconcile() }
        com.mangapill.app.data.appScope("updates").launch {
            repository.prefs.checkNewChapters.collect { UpdateCheckWorker.schedule(this@MangapillApp, it) }
        }
        // A server set up again (by hand, or from a backup) gives the titles kept for it their ids back.
        com.mangapill.app.data.appScope("servers").launch {
            repository.prefs.opdsServers.collect { LibrarySync.restoreIds(AppDatabase.getInstance(this@MangapillApp), repository.prefs) }
        }
        // Remote kill switch for broken sources (data/RemoteSources.kt).
        com.mangapill.app.data.appScope("remote-config").launch {
            com.mangapill.app.data.RemoteSources.refresh(repository.prefs)
        }
    }

    /** The home screen comes next: the widget shows the last page read, even inside its refresh pause. */
    private fun refreshWidgetOnLeaving() = registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
        override fun onActivityStopped(activity: android.app.Activity) = ContinueReadingWidget.refresh(this@MangapillApp, force = true)
        override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) = Unit
        override fun onActivityStarted(activity: android.app.Activity) = Unit
        override fun onActivityResumed(activity: android.app.Activity) = Unit
        override fun onActivityPaused(activity: android.app.Activity) = Unit
        override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) = Unit
        override fun onActivityDestroyed(activity: android.app.Activity) = Unit
    })

    /** Failures go to the app_errors table (see data/ErrorReporter.kt). */
    private fun startErrorReporting(version: String) {
        val sp = getSharedPreferences("mangapill_errors", MODE_PRIVATE)
        val store = object : com.mangapill.app.data.sync.KeyValueStore {
            override fun get(key: String): String? = sp.getString(key, null)
            override fun set(key: String, value: String?) {
                sp.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
            }
        }
        com.mangapill.app.data.ErrorReporter.configure(
            BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY, version,
            "Android ${android.os.Build.VERSION.RELEASE} (${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL})",
            store, { runCatching { cloud.accessToken() }.getOrNull() }, BaseScraper.sharedClient
        )
        // The crash handler saved the last crash to a file: send it once (the file stays for Settings).
        CrashLog.read(filesDir)?.let { report ->
            val id = report.hashCode().toString()
            if (store.get("crash_reported") != id) {
                val lines = report.lines()
                val trace = lines.drop(3).joinToString("\n")
                val first = lines.drop(3).firstOrNull { it.isNotBlank() }?.trim() ?: "Crash"
                com.mangapill.app.data.ErrorReporter.report(
                    "crash", first, NativeCrash(first, trace),
                    mapOf("device" to lines.getOrNull(0), "when" to lines.getOrNull(1))
                )
                store.set("crash_reported", id)
            }
        }
    }

    /** A crash read back from the saved report: carries its original stack trace. */
    private class NativeCrash(message: String, private val trace: String) : Throwable(message) {
        override fun printStackTrace(s: java.io.PrintWriter) { s.print(trace) }
    }

    /**
     * Image CDNs reject hot-linked requests. Every request carries the User-Agent its host expects
     * (see [BaseScraper.imageUserAgent]); the per-source Referer is added by the caller (covers and
     * pages know their source).
     */
    override fun newImageLoader(): ImageLoader {
        val client = BaseScraper.sharedClient.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().header("User-Agent", BaseScraper.imageUserAgent(request.url.host)).build())
            }
            .build()

        return ImageLoader.Builder(this)
            .callFactory(OwnServerCalls(client))
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).build() }
            // Big disk cache: this is what makes prefetched chapters readable offline.
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("image_cache")).maxSizeBytes(512L * 1024 * 1024).build() }
            .crossfade(true)
            // Covers and pages that fail to load (host, reason) go to the error reports.
            .eventListener(object : coil.EventListener {
                override fun onError(request: coil.request.ImageRequest, result: coil.request.ErrorResult) {
                    val data = request.data.toString()
                    if (!data.startsWith("http")) return
                    val host = runCatching { java.net.URI(data).host }.getOrNull() ?: "?"
                    val reason = result.throwable.message ?: result.throwable.javaClass.simpleName
                    com.mangapill.app.data.ErrorReporter.report("image", "Image failed from $host: $reason", result.throwable, mapOf("host" to host))
                }
            })
            .respectCacheHeaders(false)
            .build()
    }
}

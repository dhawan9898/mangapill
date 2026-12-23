package com.mangapill.app.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mangapill.app.MangapillApp
import com.mangapill.app.R
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The reader's choices about using mobile data, and the connection they are checked against. */
class DownloadSettings(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("mangapill_downloads", Context.MODE_PRIVATE)

    private val _wifiOnly = MutableStateFlow(prefs.getBoolean(WIFI_ONLY, false))
    /** Download saved chapters only on Wi-Fi (an unmetered connection). Off: a tap just downloads. */
    val wifiOnly: StateFlow<Boolean> = _wifiOnly

    private val _prefetchOnMobile = MutableStateFlow(prefs.getBoolean(PREFETCH_MOBILE, false))
    /** Let the reader fetch the next chapter ahead of time on mobile data too. Off by default. */
    val prefetchOnMobile: StateFlow<Boolean> = _prefetchOnMobile

    fun setWifiOnly(value: Boolean) {
        prefs.edit().putBoolean(WIFI_ONLY, value).apply()
        _wifiOnly.value = value
        // The waiting work carries the old network rule: ask again under the new one.
        DownloadWorker.schedule(app, this, replace = true)
    }

    fun setPrefetchOnMobile(value: Boolean) {
        prefs.edit().putBoolean(PREFETCH_MOBILE, value).apply()
        _prefetchOnMobile.value = value
    }

    private val connectivity get() = app.getSystemService(ConnectivityManager::class.java)

    fun isOnline(): Boolean {
        val cm = connectivity ?: return true
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun isMetered(): Boolean = connectivity?.isActiveNetworkMetered == true

    fun mayDownload(): Boolean = !_wifiOnly.value || !isMetered()

    fun mayPrefetch(): Boolean = _prefetchOnMobile.value || !isMetered()

    companion object {
        private const val WIFI_ONLY = "wifi_only"
        private const val PREFETCH_MOBILE = "prefetch_on_mobile"

        @Volatile
        private var instance: DownloadSettings? = null

        fun get(context: Context): DownloadSettings =
            instance ?: synchronized(this) { instance ?: DownloadSettings(context).also { instance = it } }
    }
}

/**
 * Keeps the download queue going when the app is in the background or was closed by Android, with a
 * notification while it runs. WorkManager starts it again after the process dies and holds it until
 * there is a connection it may use.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val downloads = (applicationContext as? MangapillApp)?.repository?.downloads ?: return Result.success()
        coroutineScope {
            val notice = launch {
                var shown = -1
                while (isActive) {
                    val left = downloads.pendingCount()
                    if (left > 0 && left != shown) {
                        // Refused when started from the background on newer Android: the download
                        // still runs, in the shorter slots ordinary background work gets.
                        runCatching { setForeground(foregroundInfo(left)) }
                        shown = left
                    }
                    delay(1_000)
                }
            }
            try {
                downloads.runQueue()
            } finally {
                notice.cancel()
            }
        }
        return if (downloads.hasWork()) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo((applicationContext as? MangapillApp)?.repository?.downloads?.pendingCount() ?: 0)

    private fun foregroundInfo(left: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        val open = applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)
            ?: Intent()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Downloading chapters")
            .setContentText(if (left == 1) "1 chapter left" else "$left chapters left")
            .setContentIntent(PendingIntent.getActivity(applicationContext, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val WORK = "chapter-downloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 41

        /**
         * [replace] drops the work already waiting: it may be sitting out a long back-off, or carry
         * an old network rule. Stopping a run loses nothing, the queue is saved.
         */
        fun schedule(context: Context, settings: DownloadSettings, replace: Boolean = false, keep: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (settings.wifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
                .build()
            // Appended, not kept: a chapter queued while the last run is finishing must not be missed.
            val policy = when {
                replace -> ExistingWorkPolicy.REPLACE
                // At start-up: whatever is already scheduled for the saved queue will do.
                keep -> ExistingWorkPolicy.KEEP
                else -> ExistingWorkPolicy.APPEND_OR_REPLACE
            }
            runCatching { WorkManager.getInstance(context).enqueueUniqueWork(WORK, policy, request) }
                .onFailure { com.mangapill.app.data.ErrorReporter.report("download", "Could not schedule downloads", it) }
        }
    }
}

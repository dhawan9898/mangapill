package com.mangapill.app.data.updates

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mangapill.app.CrossApp
import com.mangapill.app.MainActivity
import com.mangapill.app.MangapillApp
import com.mangapill.app.R
import com.mangapill.app.data.repository.SeriesUpdate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The "new chapters" notification: one, listing every series still waiting to be read. */
object UpdateNotifications {
    const val CHANNEL = "updates"
    const val ID = 42

    fun allowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun show(context: Context, pending: List<SeriesUpdate>) {
        if (pending.isEmpty() || !allowed(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "New chapters", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, ID,
            Intent(Intent.ACTION_VIEW, Uri.parse(CrossApp.UPDATES_LINK), context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val lines = pending.map { "${it.manga.title}: ${countText(it.count)}" }
        val style = NotificationCompat.InboxStyle()
        lines.take(6).forEach { style.addLine(it) }
        if (lines.size > 6) style.setSummaryText("and ${lines.size - 6} more")
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_updates)
            .setContentTitle(if (pending.size == 1) pending[0].manga.title else "New chapters in ${pending.size} series")
            .setContentText(if (pending.size == 1) countText(pending[0].count) else lines.first())
            .setStyle(if (pending.size == 1) null else style)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // The permission can be taken back between the check above and here.
        runCatching { manager.notify(ID, notification) }
    }

    fun countText(count: Int): String = if (count == 1) "1 new chapter" else "$count new chapters"
}

/** Looks for new chapters about twice a day while there is a connection, app open or not. */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? MangapillApp ?: return Result.success()
        val prefs = app.repository.prefs
        if (!prefs.checkNewChapters.value) return Result.success()
        val startedAt = System.currentTimeMillis()
        // Android stops background work after ten minutes: what was found by then is still announced,
        // and the series not reached are first in line next time.
        val result = withTimeoutOrNull(BUDGET_MS) { app.updates.check() }
        if (result?.offline != true) prefs.updatesCheckedAt = System.currentTimeMillis()
        val pending = app.repository.newChapterUpdates().first()
        if (prefs.notifyNewChapters.value && pending.any { it.foundAt >= startedAt }) UpdateNotifications.show(app, pending)
        return Result.success()
    }

    companion object {
        private const val WORK = "new-chapter-check"
        private const val EVERY_HOURS = 12L
        private const val BUDGET_MS = 8 * 60_000L

        /** Starts or stops the periodic check to match the setting. */
        fun schedule(context: Context, on: Boolean) {
            runCatching {
                val work = WorkManager.getInstance(context)
                if (!on) {
                    work.cancelUniqueWork(WORK)
                    return
                }
                val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(EVERY_HOURS, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .setRequiresBatteryNotLow(true)
                            .build()
                    )
                    .build()
                work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
            }.onFailure { com.mangapill.app.data.ErrorReporter.report("updates", "Could not schedule the new-chapter check", it) }
        }
    }
}

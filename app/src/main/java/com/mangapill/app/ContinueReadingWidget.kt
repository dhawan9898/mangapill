package com.mangapill.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import com.mangapill.app.data.local.AppDatabase
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Home-screen widget: the three series read most recently, each opening its chapter in the reader
 * (mangapill://read?...). Refreshed when reading progress changes (throttled) and when placed.
 */
class ContinueReadingWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        scope.launch {
            // A throw in a widget's coroutine would crash the whole app process.
            try { runCatching { render(context, manager, ids) } } finally { pending.finish() }
        }
    }

    companion object {
        private val scope = com.mangapill.app.data.appScope("widget")
        private const val THROTTLE_MS = 20_000L
        @Volatile private var lastRefresh = 0L
        private var later: Job? = null
        private val ROWS = listOf(
            Triple(R.id.row1, R.id.row1_title, R.id.row1_sub),
            Triple(R.id.row2, R.id.row2_title, R.id.row2_sub),
            Triple(R.id.row3, R.id.row3_title, R.id.row3_sub)
        )

        /** Re-renders every placed widget; at most every 20 s unless [force] (progress saves per page). */
        fun refresh(context: Context, force: Boolean = false) {
            runCatching { refreshNow(context, force) }
        }

        private fun refreshNow(context: Context, force: Boolean) {
            val now = System.currentTimeMillis()
            if (!force && now - lastRefresh < THROTTLE_MS) {
                // Too soon: once more when the pause is over, so the last page read is not missed.
                synchronized(this) {
                    if (later?.isActive != true) later = scope.launch {
                        delay(THROTTLE_MS - (now - lastRefresh))
                        runCatching { refreshNow(context.applicationContext, true) }
                    }
                }
                return
            }
            lastRefresh = now
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app) ?: return
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, ContinueReadingWidget::class.java)) }.getOrNull() ?: return
            if (ids.isEmpty()) return
            scope.launch { runCatching { render(app, manager, ids) } }
        }

        private suspend fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val rows = runCatching { AppDatabase.getInstance(context).historyDao().getHistoryRows().first().take(3) }.getOrDefault(emptyList())
            val views = RemoteViews(context.packageName, R.layout.widget_continue_reading)
            views.setViewVisibility(R.id.widget_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
            // The heading opens the app.
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            if (launch != null) {
                views.setOnClickPendingIntent(R.id.widget_heading, PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            ROWS.forEachIndexed { i, (row, title, sub) ->
                val r = rows.getOrNull(i)
                if (r == null) {
                    views.setViewVisibility(row, View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(row, View.VISIBLE)
                views.setTextViewText(title, r.manga.title)
                val chapter = if (r.chapterNumber % 1f == 0f) r.chapterNumber.toInt().toString() else r.chapterNumber.toString()
                val ago = DateUtils.getRelativeTimeSpanString(r.lastReadAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                views.setTextViewText(sub, "Ch. $chapter · $ago")
                // Entity ids are "source:id"; the reader wants them apart.
                val src = r.manga.sourceId
                val mangaId = r.manga.id.removePrefix("$src:")
                val uri = Uri.Builder().scheme("mangapill").authority("read")
                    .appendQueryParameter("src", src).appendQueryParameter("manga", mangaId)
                    .appendQueryParameter("chapter", r.chapterId).appendQueryParameter("num", r.chapterNumber.toString()).build()
                val open = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                views.setOnClickPendingIntent(row, PendingIntent.getActivity(context, 100 + i, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            manager.updateAppWidget(ids, views)
        }
    }
}

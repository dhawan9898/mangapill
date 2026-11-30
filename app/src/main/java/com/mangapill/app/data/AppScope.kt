package com.mangapill.app.data

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * A scope for app-wide background work (sync, downloads, widgets). An exception nobody caught in a
 * plain scope goes to the thread's uncaught handler and kills the app; here it is logged and
 * reported, and the other jobs carry on. [report] is off for the error reporter's own scope, so a
 * failing upload cannot report itself in a loop.
 */
fun appScope(name: String, dispatcher: CoroutineDispatcher = Dispatchers.IO, report: Boolean = true): CoroutineScope {
    val handler = CoroutineExceptionHandler { _, error ->
        runCatching { Log.w("Mangapill", "$name: background job failed", error) }
        if (report) runCatching { ErrorReporter.report(name, error.message ?: error.toString(), error) }
    }
    return CoroutineScope(SupervisorJob() + dispatcher + handler)
}

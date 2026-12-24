package com.mangapill.app.ui.screens.library

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mangapill.app.data.updates.UpdateNotifications

/**
 * Null when notifications can already be shown; otherwise what asks for them. Android asks only
 * once or twice: after a refusal this opens the app's notification settings instead.
 */
@Composable
internal fun rememberNotificationRequest(): (() -> Unit)? {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(UpdateNotifications.allowed(context)) }
    // The reader may come back from the system settings having changed it.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) { owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { allowed = UpdateNotifications.allowed(context) } }
    val openSettings = {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
        Unit
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = UpdateNotifications.allowed(context)
        if (!granted) openSettings()
    }
    if (allowed) return null
    return {
        if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else openSettings()
    }
}

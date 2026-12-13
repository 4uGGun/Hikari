package app.hikari.ui.updates

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.hikari.updates.UpdateNotifier

/** Whether the app may show notifications, and a way to ask for it. */
@Stable
class NotificationPermission internal constructor(granted: Boolean) {
    var granted by mutableStateOf(granted)
        internal set
    internal var ask: () -> Unit = {}

    /** Android 13+: the system dialog; otherwise (or when it was refused for good) — the app's notification settings. */
    fun request() = ask()
}

@Composable
fun rememberNotificationPermission(onResult: (Boolean) -> Unit = {}): NotificationPermission {
    val context = LocalContext.current
    val state = remember { NotificationPermission(UpdateNotifier.canNotify(context)) }
    var refused by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // Refused twice: the system stops asking, so the second time the settings open instead.
        if (!ok && refused) openNotificationSettings(context)
        if (!ok) refused = true
        state.granted = UpdateNotifier.canNotify(context)
        onResult(state.granted)
    }
    state.ask = {
        if (Build.VERSION.SDK_INT >= 33 && !NotificationPermissionCheck.permissionGranted(context)) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings(context)
        }
    }
    // Coming back from the system settings.
    LifecycleResumeEffect(Unit) {
        state.granted = UpdateNotifier.canNotify(context)
        onPauseOrDispose { }
    }
    return state
}

private object NotificationPermissionCheck {
    fun permissionGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
}

fun openNotificationSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 26) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
    }
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

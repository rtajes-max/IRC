package es.rogertp.onda.ui.nav

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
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
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Lo que Android puede estar impidiendo (avisos, funcionar con la pantalla apagada) y cómo arreglarlo. */
class SystemGate(
    val notificationsBlocked: Boolean,
    val batteryLimited: Boolean,
    val allowNotifications: () -> Unit,
    val removeBatteryLimit: () -> Unit,
)

private const val PREFS = "onda"
private const val ASKED = "avisos_pedidos"

@Composable
fun rememberSystemGate(): SystemGate {
    val context = LocalContext.current
    var blocked by remember { mutableStateOf(notificationsBlocked(context)) }
    var limited by remember { mutableStateOf(batteryLimited(context)) }
    var askedAt by remember { mutableStateOf(0L) }
    var fromRow by remember { mutableStateOf(false) }

    LifecycleResumeEffect(context) {
        blocked = notificationsBlocked(context)
        limited = batteryLimited(context)
        onPauseOrDispose { }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        blocked = !granted
        // Si Android contesta «no» al instante es que ya no enseña la pregunta: se abren sus ajustes.
        if (!granted && fromRow && SystemClock.elapsedRealtime() - askedAt < 400) openNotificationSettings(context)
        fromRow = false
    }

    // La primera vez que se llega a los chats se pide permiso para avisar (Android 13+).
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && blocked) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(ASKED, false)) {
                prefs.edit().putBoolean(ASKED, true).apply()
                askedAt = SystemClock.elapsedRealtime()
                runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }

    return SystemGate(
        notificationsBlocked = blocked,
        batteryLimited = limited,
        allowNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                fromRow = true
                askedAt = SystemClock.elapsedRealtime()
                runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }.onFailure { openNotificationSettings(context) }
            } else {
                openNotificationSettings(context)
            }
        },
        removeBatteryLimit = { askBatteryExemption(context) },
    )
}

private fun notificationsBlocked(context: Context): Boolean = !NotificationManagerCompat.from(context).areNotificationsEnabled()

private fun batteryLimited(context: Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    return !power.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

@android.annotation.SuppressLint("BatteryLife")
private fun askBatteryExemption(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(direct) }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

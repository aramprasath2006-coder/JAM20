package com.research.ocula20.receiver

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.research.ocula20.prefs.Jam20Preferences
import com.research.ocula20.service.BreakForegroundService
import com.research.ocula20.ui.MainActivity

/**
 * Automatically starts a fresh 20-minute cycle on device reboot ONLY if the user
 * kept JAM 20 active AND enabled "Start automatically after reboot".
 * Never resumes an incomplete pre-reboot timer.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.LOCKED_BOOT_COMPLETED"
        ) {
            return
        }

        val prefs = Jam20Preferences(context)
        if (!prefs.isServiceEnabled || !prefs.autoStartAfterReboot) {
            return
        }

        if (!Settings.canDrawOverlays(context)) {
            showPermissionRequiredNotification(context)
            return
        }

        val serviceIntent = Intent(context, BreakForegroundService::class.java).apply {
            this.action = BreakForegroundService.ACTION_BOOT_FRESH_START
        }

        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (_: Exception) {
            // Android 14+ OEM background start restriction fallback: notify user to tap once
            showPermissionRequiredNotification(context)
        }
    }

    private fun showPermissionRequiredNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    BreakForegroundService.CHANNEL_WARNING,
                    "JAM 20 Break Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val openIntent = PendingIntent.getActivity(
            context,
            200,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(context, BreakForegroundService.CHANNEL_WARNING)
            .setContentTitle("JAM 20 – Resume Eye Break Protection")
            .setContentText("Tap to verify overlay permission and resume your fresh 20-minute cycle.")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        nm.notify(BreakForegroundService.NOTIF_ID_PERMISSION, notif)
    }
}

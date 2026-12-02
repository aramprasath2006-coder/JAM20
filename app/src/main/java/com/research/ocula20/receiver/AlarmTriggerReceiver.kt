package com.research.ocula20.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.research.ocula20.prefs.Jam20Preferences
import com.research.ocula20.service.BreakForegroundService

/**
 * Receives AlarmManager wakeups for 20-minute completion, post-notification blackout launch,
 * and task-removal service recovery so BreakForegroundService keeps running across every app and tab.
 */
class AlarmTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Jam20Preferences(context)
        if (!prefs.isServiceEnabled) return

        val action = intent.action ?: return
        val serviceIntent = Intent(context, BreakForegroundService::class.java).apply {
            this.action = action
        }

        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (_: Exception) {
            // Safe guard for strict OEM background restrictions
        }
    }
}

package com.research.ocula20.prefs

import android.content.Context

class Jam20Preferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isServiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SERVICE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_SERVICE_ENABLED, value).apply()

    var workIntervalMinutes: Int
        get() = prefs.getInt(KEY_WORK_MINUTES, DEFAULT_WORK_MINUTES)
        set(value) = prefs.edit().putInt(KEY_WORK_MINUTES, value.coerceIn(1, 120)).apply()

    var breakDurationSeconds: Int
        get() = prefs.getInt(KEY_BREAK_SECONDS, DEFAULT_BREAK_SECONDS)
        set(value) = prefs.edit().putInt(KEY_BREAK_SECONDS, value.coerceIn(5, 120)).apply()

    var warningNotificationEnabled: Boolean
        get() = prefs.getBoolean(KEY_WARNING_ENABLED, DEFAULT_WARNING_ENABLED)
        set(value) = prefs.edit().putBoolean(KEY_WARNING_ENABLED, value).apply()

    var soundAndVibrationEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND_VIBRATION, DEFAULT_SOUND_VIBRATION)
        set(value) = prefs.edit().putBoolean(KEY_SOUND_VIBRATION, value).apply()

    var autoStartAfterReboot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BOOT, DEFAULT_AUTO_BOOT)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BOOT, value).apply()

    var totalCompletedBreaks: Int
        get() = prefs.getInt(KEY_TOTAL_BREAKS, 0)
        set(value) = prefs.edit().putInt(KEY_TOTAL_BREAKS, value.coerceAtLeast(0)).apply()

    var participantId: String
        get() = prefs.getString(KEY_PARTICIPANT_ID, DEFAULT_PARTICIPANT_ID) ?: DEFAULT_PARTICIPANT_ID
        set(value) = prefs.edit().putString(KEY_PARTICIPANT_ID, value.ifBlank { DEFAULT_PARTICIPANT_ID }).apply()

    var activeCycleEndWallMs: Long
        get() = prefs.getLong(KEY_CYCLE_END_WALL_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_CYCLE_END_WALL_MS, value.coerceAtLeast(0L)).apply()

    companion object {
        private const val PREFS_NAME = "jam20_settings_prefs"
        private const val KEY_SERVICE_ENABLED = "service_enabled"
        private const val KEY_WORK_MINUTES = "work_interval_minutes"
        private const val KEY_BREAK_SECONDS = "break_duration_seconds"
        private const val KEY_WARNING_ENABLED = "warning_notification_enabled"
        private const val KEY_SOUND_VIBRATION = "sound_and_vibration_enabled"
        private const val KEY_AUTO_BOOT = "auto_start_after_reboot"
        private const val KEY_TOTAL_BREAKS = "total_completed_breaks"
        private const val KEY_PARTICIPANT_ID = "participant_id"
        private const val KEY_CYCLE_END_WALL_MS = "active_cycle_end_wall_ms"

        const val DEFAULT_WORK_MINUTES = 1
        const val DEFAULT_BREAK_SECONDS = 20
        const val DEFAULT_WARNING_ENABLED = true
        const val DEFAULT_SOUND_VIBRATION = true
        const val DEFAULT_AUTO_BOOT = true
        const val DEFAULT_PARTICIPANT_ID = "RESEARCH-01"
    }
}

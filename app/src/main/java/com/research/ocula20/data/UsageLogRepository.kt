package com.research.ocula20.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class UsageLogRepository(
    private val context: Context,
    private val participantId: String
) {
    private val prefs = context.getSharedPreferences("jam20_usage_logs", Context.MODE_PRIVATE)
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)

    private fun todayKey(): String = dateFmt.format(Date())

    fun incrementTodayScreenSeconds(delta: Long) {
        val key = "screen_${todayKey()}"
        prefs.edit().putLong(key, prefs.getLong(key, 0L) + delta).apply()
    }

    fun recordScreenOnSession() {
        val key = "sessions_${todayKey()}"
        prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).apply()
    }

    fun getTodayScreenSeconds(): Long = prefs.getLong("screen_${todayKey()}", 0L)
    fun getTodayAttendedBreaks(): Int = prefs.getInt("attended_${todayKey()}", 0)
    fun getTodaySkippedBreaks(): Int = prefs.getInt("skipped_${todayKey()}", 0)

    fun getBreakLogCsvFile(): File {
        val dir = File(context.filesDir, "research_logs").apply { mkdirs() }
        val file = File(dir, "JAM20_Break_Attendance_Log.csv")
        if (!file.exists()) {
            file.writeText(
                "Participant ID,Date,Start Time,End Time,Target (s),Attended (s),Status,Screen Time at Break (s)\n"
            )
        }
        return file
    }

    fun appendBreakLog(
        startMs: Long,
        endMs: Long,
        targetSeconds: Int,
        attendedSeconds: Int,
        status: String,
        screenTimeAtBreak: Long
    ) {
        val today = todayKey()
        val key = if (status == "attended") "attended_$today" else "skipped_$today"
        prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).apply()

        val row = listOf(
            participantId,
            today,
            isoFmt.format(Date(startMs)),
            isoFmt.format(Date(endMs)),
            targetSeconds.toString(),
            attendedSeconds.toString(),
            status,
            screenTimeAtBreak.toString()
        ).joinToString(",") + "\n"

        getBreakLogCsvFile().appendText(row)
        writeDailyAnalyticsCsv()
    }

    fun writeDailyAnalyticsCsv(): File {
        val dir = File(context.filesDir, "research_logs").apply { mkdirs() }
        val file = File(dir, "JAM20_Daily_Analytics_${todayKey()}.csv")
        val screenSec = getTodayScreenSeconds()
        val attended = getTodayAttendedBreaks()
        val skipped = getTodaySkippedBreaks()
        val total = attended + skipped
        val compliance = if (total > 0) (attended * 100) / total else 0
        val sessions = prefs.getInt("sessions_${todayKey()}", 1)

        val csv = buildString {
            appendLine("Date,Participant ID,Total Screen Time (s),Total Screen Time (min),Sessions,Total Breaks,Attended,Skipped,Compliance (%)")
            appendLine(
                "${todayKey()},$participantId,$screenSec,${String.format(Locale.US, "%.2f", screenSec / 60.0)},$sessions,$total,$attended,$skipped,$compliance"
            )
        }
        file.writeText(csv)
        return file
    }
}

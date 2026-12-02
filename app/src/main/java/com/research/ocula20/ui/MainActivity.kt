package com.research.ocula20.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.research.ocula20.R
import com.research.ocula20.accessibility.Jam20AccessibilityService
import com.research.ocula20.data.UsageLogRepository
import com.research.ocula20.prefs.Jam20Preferences
import com.research.ocula20.service.BreakForegroundService

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Jam20Preferences
    private lateinit var repository: UsageLogRepository

    private lateinit var statusValue: TextView
    private lateinit var countdownValue: TextView
    private lateinit var completedBreaksValue: TextView
    private lateinit var screenTimeValue: TextView
    private lateinit var overlayPermStatus: TextView
    private lateinit var notifPermStatus: TextView
    private lateinit var accessPermStatus: TextView

    private lateinit var warningSwitch: SwitchCompat
    private lateinit var soundSwitch: SwitchCompat
    private lateinit var bootSwitch: SwitchCompat

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BreakForegroundService.ACTION_TIMER_TICK) return
            val isActive = intent.getBooleanExtra(BreakForegroundService.EXTRA_IS_ACTIVE, false)
            val isGrace = intent.getBooleanExtra(BreakForegroundService.EXTRA_IS_POST_NOTIF_GRACE, false)
            val remaining = intent.getIntExtra(
                BreakForegroundService.EXTRA_REMAINING_SECONDS,
                prefs.workIntervalMinutes * 60
            )
            val completed = intent.getIntExtra(
                BreakForegroundService.EXTRA_COMPLETED_BREAKS,
                prefs.totalCompletedBreaks
            )
            val screenSec = intent.getLongExtra(
                BreakForegroundService.EXTRA_TODAY_SCREEN_SECONDS,
                repository.getTodayScreenSeconds()
            )
            renderDashboard(isActive, isGrace, remaining, completed, screenSec)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = Jam20Preferences(this)
        repository = UsageLogRepository(this, prefs.participantId)

        statusValue = findViewById(R.id.tvServiceStatus)
        countdownValue = findViewById(R.id.tvCountdown)
        completedBreaksValue = findViewById(R.id.tvCompletedBreaks)
        screenTimeValue = findViewById(R.id.tvScreenTime)
        overlayPermStatus = findViewById(R.id.tvOverlayPerm)
        notifPermStatus = findViewById(R.id.tvNotifPerm)
        accessPermStatus = findViewById(R.id.tvAccessPerm)

        warningSwitch = findViewById(R.id.swWarningNotif)
        soundSwitch = findViewById(R.id.swSoundVibration)
        bootSwitch = findViewById(R.id.swAutoBoot)

        warningSwitch.isChecked = prefs.warningNotificationEnabled
        soundSwitch.isChecked = prefs.soundAndVibrationEnabled
        bootSwitch.isChecked = prefs.autoStartAfterReboot

        warningSwitch.setOnCheckedChangeListener { _, checked -> prefs.warningNotificationEnabled = checked }
        soundSwitch.setOnCheckedChangeListener { _, checked -> prefs.soundAndVibrationEnabled = checked }
        bootSwitch.setOnCheckedChangeListener { _, checked -> prefs.autoStartAfterReboot = checked }

        findViewById<Button>(R.id.btnStartService).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Please grant 'Display over other apps' first so the 20s blackout can appear above EVERY app.",
                    Toast.LENGTH_LONG
                ).show()
                openOverlaySettings()
                return@setOnClickListener
            }
            requestNotificationPermission()
            prefs.isServiceEnabled = true
            val svc = Intent(this, BreakForegroundService::class.java).apply {
                action = BreakForegroundService.ACTION_START_SERVICE
            }
            ContextCompat.startForegroundService(this, svc)
            Toast.makeText(
                this,
                "JAM 20 started! Running continuously in the background across all apps and tabs.",
                Toast.LENGTH_SHORT
            ).show()
            renderDashboard(
                true,
                false,
                prefs.workIntervalMinutes * 60,
                prefs.totalCompletedBreaks,
                repository.getTodayScreenSeconds()
            )
        }

        findViewById<Button>(R.id.btnStopService).setOnClickListener {
            prefs.isServiceEnabled = false
            val svc = Intent(this, BreakForegroundService::class.java).apply {
                action = BreakForegroundService.ACTION_STOP_SERVICE
            }
            try {
                startService(svc)
            } catch (_: Exception) {}
            renderDashboard(
                false,
                false,
                prefs.workIntervalMinutes * 60,
                prefs.totalCompletedBreaks,
                repository.getTodayScreenSeconds()
            )
        }

        findViewById<Button>(R.id.btnTestBlackout).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                openOverlaySettings()
                return@setOnClickListener
            }
            requestNotificationPermission()
            val svc = Intent(this, BreakForegroundService::class.java).apply {
                action = BreakForegroundService.ACTION_TEST_ALERT_THEN_BLACKOUT
            }
            ContextCompat.startForegroundService(this, svc)
            Toast.makeText(
                this,
                "Notification sent! Switch to YouTube, Chrome, or WhatsApp now — black screen appears over ANY app in 5s.",
                Toast.LENGTH_LONG
            ).show()
        }

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener { openOverlaySettings() }
        findViewById<Button>(R.id.btnNotifPermission).setOnClickListener { requestNotificationPermission() }
        findViewById<Button>(R.id.btnAccessPermission).setOnClickListener {
            openSettingsSafely(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnBatteryPermission).setOnClickListener {
            openSettingsSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }

        findViewById<Button>(R.id.btnExportCsv).setOnClickListener {
            val csvFile = repository.writeDailyAnalyticsCsv()
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", csvFile)
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, "Export JAM 20 Daily Analytics CSV"))
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(BreakForegroundService.ACTION_TIMER_TICK)
        ContextCompat.registerReceiver(
            this,
            tickReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        renderDashboard(
            BreakForegroundService.isServiceRunning.get(),
            BreakForegroundService.isPostNotifGraceActive,
            BreakForegroundService.latestRemainingSeconds,
            prefs.totalCompletedBreaks,
            repository.getTodayScreenSeconds()
        )
        refreshPermissionStatus()
    }

    override fun onPause() {
        try {
            unregisterReceiver(tickReceiver)
        } catch (_: Exception) {}
        super.onPause()
    }

    private fun renderDashboard(
        isActive: Boolean,
        isGrace: Boolean,
        remainingSeconds: Int,
        completedBreaks: Int,
        todayScreenSeconds: Long
    ) {
        statusValue.text = when {
            isGrace -> "NOTIFICATION SENT · BLACKOUT IN 5s"
            isActive -> "ACTIVE · BACKGROUND ON"
            else -> "STOPPED"
        }
        val mins = remainingSeconds / 60
        val secs = remainingSeconds % 60
        countdownValue.text = String.format(java.util.Locale.US, "%02d:%02d", mins, secs)
        completedBreaksValue.text = completedBreaks.toString()
        val hrs = todayScreenSeconds / 3600
        val sMins = (todayScreenSeconds % 3600) / 60
        screenTimeValue.text = String.format(java.util.Locale.US, "%dh %02dm", hrs, sMins)
    }

    private fun refreshPermissionStatus() {
        overlayPermStatus.text = if (Settings.canDrawOverlays(this)) "Granted" else "Required"
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        notifPermStatus.text = if (notifGranted) "Granted" else "Required"
        accessPermStatus.text = if (Jam20AccessibilityService.isEnabled(this)) "Enabled" else "Optional / Recommended"
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        openSettingsSafely(intent)
    }

    private fun openSettingsSafely(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                Toast.makeText(this, "Please open Android Settings → Apps → JAM 20", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    101
                )
            }
        }
    }
}

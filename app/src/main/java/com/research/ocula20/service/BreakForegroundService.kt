package com.research.ocula20.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.research.ocula20.data.UsageLogRepository
import com.research.ocula20.overlay.BlackoutOverlayActivity
import com.research.ocula20.overlay.BlackoutOverlayController
import com.research.ocula20.prefs.Jam20Preferences
import com.research.ocula20.receiver.AlarmTriggerReceiver
import com.research.ocula20.ui.MainActivity
import com.research.ocula20.worker.DriveSyncWorker
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BreakForegroundService — Long-Running Background Service with Persistent Notification:
 * - Houses the 20-minute timer logic so it continues running nonstop even when JAM 20 is in
 *   the background, the user switches to YouTube / Chrome / Instagram / WhatsApp, or swipes
 *   JAM 20 from Recent Apps.
 * - Uses SystemClock.elapsedRealtime() + AlarmManager.setAndAllowWhileIdle() so the timer
 *   never pauses or drifts under Android background execution limits.
 * - Pauses only when the phone display is turned OFF, and resumes when turned back ON.
 * - At 19 minutes, sends an early heads-up warning (when enabled).
 * - At 20 minutes:
 *     1) FIRST delivers a high-priority heads-up notification ("20 Minutes Complete!").
 *     2) Waits 5 seconds so the user sees the notification first.
 *     3) THEN displays the pure-black (#000000) 20 -> 1 full-screen overlay ABOVE EVERY APP
 *        (using TYPE_APPLICATION_OVERLAY with automatic BlackoutOverlayActivity full-screen-intent
 *        fallback on strict OEM ROMs).
 * - After 20 seconds, dismisses automatically back to the active app, logs CSV + Drive sync,
 *   and starts the next fresh 20-minute cycle automatically.
 */
class BreakForegroundService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Jam20Preferences
    private lateinit var repository: UsageLogRepository
    private lateinit var overlayController: BlackoutOverlayController

    private var isScreenInteractive = true
    private var cycleEndElapsedMs = 0L
    private var pausedRemainingMs = 0L
    private var lastTickElapsedMs = 0L
    private var warningSentForCycle = false
    private var twentyMinNotifSentForCycle = false
    private var isWaitingPostNotification = false
    private var tickerScheduled = false
    private var receiverRegistered = false
    private var notifUpdateCounter = 0

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val now = SystemClock.elapsedRealtime()
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    if (isScreenInteractive && cycleEndElapsedMs > 0L && !isWaitingPostNotification && !overlayController.isOverlayVisible()) {
                        pausedRemainingMs = (cycleEndElapsedMs - now).coerceAtLeast(1000L)
                        prefs.activeCycleEndWallMs = 0L
                        cancelAlarm(REQ_ALARM_20MIN, ACTION_ALARM_20MIN_COMPLETE)
                    }
                    isScreenInteractive = false
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val wasOff = !isScreenInteractive
                    isScreenInteractive = true
                    lastTickElapsedMs = now
                    if (wasOff) {
                        repository.recordScreenOnSession()
                        if (isServiceRunning.get() && !overlayController.isOverlayVisible() && !isWaitingPostNotification) {
                            val resumeMs = if (pausedRemainingMs > 0L) {
                                pausedRemainingMs
                            } else {
                                (prefs.workIntervalMinutes * 60_000L).coerceAtLeast(60_000L)
                            }
                            pausedRemainingMs = 0L
                            scheduleCycleEndingAfter(resumeMs)
                        }
                    }
                }
            }
        }
    }

    private val launchBlackoutRunnable = Runnable {
        proceedToBlackoutAfterNotification()
    }

    private val secondTicker = object : Runnable {
        override fun run() {
            if (!isServiceRunning.get()) return

            val now = SystemClock.elapsedRealtime()
            val intervalTotalSeconds = (prefs.workIntervalMinutes * 60).coerceAtLeast(60)
            val warningLeadSeconds = if (intervalTotalSeconds > 60) 60 else 10

            if (isScreenInteractive && !overlayController.isOverlayVisible() && !isWaitingPostNotification) {
                val deltaSec = if (lastTickElapsedMs > 0L) {
                    ((now - lastTickElapsedMs) / 1000L).coerceIn(0L, 15L)
                } else {
                    1L
                }
                if (deltaSec > 0L) {
                    repository.incrementTodayScreenSeconds(deltaSec)
                    lastTickElapsedMs = now
                }

                if (cycleEndElapsedMs <= 0L) {
                    scheduleCycleEndingAfter(intervalTotalSeconds * 1000L)
                }

                val remainingMs = (cycleEndElapsedMs - now).coerceAtLeast(0L)
                val remainingSeconds = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
                latestRemainingSeconds = remainingSeconds
                isPostNotifGraceActive = false

                // 1-minute early heads-up warning at 19:00
                if (prefs.warningNotificationEnabled &&
                    remainingSeconds in 1..warningLeadSeconds &&
                    !warningSentForCycle
                ) {
                    warningSentForCycle = true
                    sendPreBreakWarningNotification()
                }

                if (remainingMs <= 0L) {
                    trigger20MinuteNotificationThenBlackout()
                } else {
                    notifUpdateCounter += 1
                    if (notifUpdateCounter >= 10) {
                        notifUpdateCounter = 0
                        updateForegroundNotification(remainingSeconds, false)
                    }
                }

                broadcastTimerState(remainingSeconds, false)
            } else {
                lastTickElapsedMs = now
            }

            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Jam20Preferences(this)
        repository = UsageLogRepository(this, prefs.participantId)
        overlayController = BlackoutOverlayController(this)

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        isScreenInteractive = powerManager.isInteractive
        lastTickElapsedMs = SystemClock.elapsedRealtime()

        createNotificationChannels()
        registerScreenStateReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopJam20Completely()
                return START_NOT_STICKY
            }
            ACTION_TEST_ALERT_THEN_BLACKOUT, ACTION_TEST_OVERLAY -> {
                if (!isServiceRunning.get()) {
                    startForegroundSafely(prefs.workIntervalMinutes * 60, false)
                    isServiceRunning.set(true)
                    ensureTickerRunning()
                }
                trigger20MinuteNotificationThenBlackout()
                return START_STICKY
            }
            ACTION_ALARM_20MIN_COMPLETE -> {
                if (!prefs.isServiceEnabled) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!isServiceRunning.get()) {
                    isServiceRunning.set(true)
                    startForegroundSafely(0, true)
                    ensureTickerRunning()
                }
                if (isScreenInteractive && !overlayController.isOverlayVisible()) {
                    trigger20MinuteNotificationThenBlackout()
                }
                return START_STICKY
            }
            ACTION_ALARM_LAUNCH_BLACKOUT -> {
                if (!prefs.isServiceEnabled) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!isServiceRunning.get()) {
                    isServiceRunning.set(true)
                    startForegroundSafely(0, true)
                    ensureTickerRunning()
                    isWaitingPostNotification = true
                }
                proceedToBlackoutAfterNotification()
                return START_STICKY
            }
            ACTION_BOOT_FRESH_START -> {
                if (!prefs.isServiceEnabled || !prefs.autoStartAfterReboot) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                prefs.activeCycleEndWallMs = 0L
                startFreshCycleAndForeground()
                return START_STICKY
            }
            ACTION_ALARM_RESTART_SERVICE, null -> {
                if (!prefs.isServiceEnabled) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                resumeOrStartCycleInForeground()
                return START_STICKY
            }
            ACTION_FALLBACK_BREAK_COMPLETE -> {
                val startMs = intent.getLongExtra(EXTRA_BREAK_START_MS, System.currentTimeMillis() - 20_000L)
                val duration = intent.getIntExtra(EXTRA_BREAK_DURATION_SEC, prefs.breakDurationSeconds)
                cancelFallbackNotification()
                if (isServiceRunning.get() || prefs.isServiceEnabled) {
                    if (!isServiceRunning.get()) {
                        isServiceRunning.set(true)
                        startForegroundSafely(prefs.workIntervalMinutes * 60, false)
                        ensureTickerRunning()
                    }
                    prefs.totalCompletedBreaks += 1
                    repository.appendBreakLog(
                        startMs = startMs,
                        endMs = System.currentTimeMillis(),
                        targetSeconds = duration,
                        attendedSeconds = duration,
                        status = "attended",
                        screenTimeAtBreak = repository.getTodayScreenSeconds()
                    )
                    enqueueDriveSync()
                    startNextFreshCycle()
                }
                return START_STICKY
            }
            ACTION_START_SERVICE -> {
                prefs.isServiceEnabled = true
                prefs.activeCycleEndWallMs = 0L
                startFreshCycleAndForeground()
                return START_STICKY
            }
            else -> return START_STICKY
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep JAM 20 running even if the user swipes the app away from Recent Apps
        if (prefs.isServiceEnabled) {
            scheduleAlarm(1200L, ACTION_ALARM_RESTART_SERVICE, REQ_ALARM_RESTART)
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun resumeOrStartCycleInForeground() {
        val savedEndWall = prefs.activeCycleEndWallMs
        val nowWall = System.currentTimeMillis()
        val remainingMs = if (savedEndWall > nowWall) {
            savedEndWall - nowWall
        } else {
            (prefs.workIntervalMinutes * 60_000L).coerceAtLeast(60_000L)
        }
        val remainingSec = ((remainingMs + 999L) / 1000L).toInt()
        isServiceRunning.set(true)
        isWaitingPostNotification = false
        isPostNotifGraceActive = false
        latestRemainingSeconds = remainingSec

        startForegroundSafely(remainingSec, false)
        scheduleCycleEndingAfter(remainingMs)
        ensureTickerRunning()
        broadcastTimerState(remainingSec, false)
    }

    private fun startFreshCycleAndForeground() {
        isServiceRunning.set(true)
        isWaitingPostNotification = false
        isPostNotifGraceActive = false
        warningSentForCycle = false
        twentyMinNotifSentForCycle = false
        pausedRemainingMs = 0L
        mainHandler.removeCallbacks(launchBlackoutRunnable)
        cancelAlarm(REQ_ALARM_BLACKOUT, ACTION_ALARM_LAUNCH_BLACKOUT)
        cancelWarningNotification()

        val totalSeconds = (prefs.workIntervalMinutes * 60).coerceAtLeast(60)
        latestRemainingSeconds = totalSeconds

        startForegroundSafely(totalSeconds, false)
        scheduleCycleEndingAfter(totalSeconds * 1000L)
        ensureTickerRunning()
        broadcastTimerState(totalSeconds, false)
    }

    private fun startForegroundSafely(remainingSeconds: Int, isGrace: Boolean) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIF_ID_FOREGROUND,
            buildForegroundNotification(remainingSeconds, isGrace),
            fgsType
        )
    }

    private fun ensureTickerRunning() {
        lastTickElapsedMs = SystemClock.elapsedRealtime()
        if (!tickerScheduled) {
            mainHandler.removeCallbacks(secondTicker)
            tickerScheduled = true
            mainHandler.postDelayed(secondTicker, 1000L)
        }
    }

    private fun scheduleCycleEndingAfter(durationMs: Long) {
        val safeMs = durationMs.coerceAtLeast(1000L)
        val nowElapsed = SystemClock.elapsedRealtime()
        cycleEndElapsedMs = nowElapsed + safeMs
        prefs.activeCycleEndWallMs = System.currentTimeMillis() + safeMs
        if (isScreenInteractive) {
            scheduleAlarm(safeMs, ACTION_ALARM_20MIN_COMPLETE, REQ_ALARM_20MIN)
        }
    }

    /**
     * Step 1 at 20:00: Send the high-priority heads-up notification FIRST.
     * Step 2: Wait 5 seconds so the user sees the notification before the screen turns black.
     * Step 3: Launch the pure-black 20 -> 1 overlay over any active app.
     */
    private fun trigger20MinuteNotificationThenBlackout() {
        if (isWaitingPostNotification || overlayController.isOverlayVisible()) return

        isWaitingPostNotification = true
        isPostNotifGraceActive = true
        twentyMinNotifSentForCycle = true
        latestRemainingSeconds = 0
        cancelAlarm(REQ_ALARM_20MIN, ACTION_ALARM_20MIN_COMPLETE)

        send20MinuteBreakNotification()
        updateForegroundNotification(0, true)
        broadcastTimerState(0, true)

        mainHandler.removeCallbacks(launchBlackoutRunnable)
        mainHandler.postDelayed(launchBlackoutRunnable, POST_NOTIFICATION_DELAY_MS)
        scheduleAlarm(POST_NOTIFICATION_DELAY_MS, ACTION_ALARM_LAUNCH_BLACKOUT, REQ_ALARM_BLACKOUT)
    }

    private fun proceedToBlackoutAfterNotification() {
        if (!isWaitingPostNotification || !isServiceRunning.get()) return
        isWaitingPostNotification = false
        isPostNotifGraceActive = false
        mainHandler.removeCallbacks(launchBlackoutRunnable)
        cancelAlarm(REQ_ALARM_BLACKOUT, ACTION_ALARM_LAUNCH_BLACKOUT)

        if (!isScreenInteractive) {
            // If user locked screen during the 5s window, restart fresh cycle when unlocked
            pausedRemainingMs = (prefs.workIntervalMinutes * 60_000L).coerceAtLeast(60_000L)
            return
        }

        launchBreakOverlay()
    }

    private fun stopJam20Completely() {
        prefs.isServiceEnabled = false
        prefs.activeCycleEndWallMs = 0L
        isServiceRunning.set(false)
        isWaitingPostNotification = false
        isPostNotifGraceActive = false
        tickerScheduled = false
        cycleEndElapsedMs = 0L
        pausedRemainingMs = 0L

        mainHandler.removeCallbacks(secondTicker)
        mainHandler.removeCallbacks(launchBlackoutRunnable)
        cancelAllAlarms()
        overlayController.dismiss()
        cancelWarningNotification()

        latestRemainingSeconds = prefs.workIntervalMinutes * 60
        broadcastTimerState(latestRemainingSeconds, false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun launchBreakOverlay() {
        val breakDuration = prefs.breakDurationSeconds
        val startMs = System.currentTimeMillis()
        val screenTimeAtBreak = repository.getTodayScreenSeconds()
        cancelWarningNotification()

        val shown = if (Settings.canDrawOverlays(this)) {
            overlayController.show(
                durationSeconds = breakDuration,
                onComplete = { attendedSeconds, completed ->
                    if (!isServiceRunning.get()) return@show

                    if (completed) {
                        prefs.totalCompletedBreaks += 1
                    }
                    repository.appendBreakLog(
                        startMs = startMs,
                        endMs = System.currentTimeMillis(),
                        targetSeconds = breakDuration,
                        attendedSeconds = attendedSeconds,
                        status = if (completed) "attended" else "skipped",
                        screenTimeAtBreak = screenTimeAtBreak
                    )
                    enqueueDriveSync()

                    // Immediately begin a fresh 20-minute background cycle after returning to the active app
                    startNextFreshCycle()
                }
            )
        } else {
            sendMissingOverlayPermissionNotification()
            false
        }

        // If WindowManager overlay is blocked by an OEM ROM or missing permission, launch
        // full-screen-intent BlackoutOverlayActivity so the black screen STILL appears over every app
        if (!shown) {
            launchFullScreenBlackoutFallback(breakDuration)
        }
    }

    private fun launchFullScreenBlackoutFallback(durationSeconds: Int) {
        val fullScreenIntent = Intent(this, BlackoutOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            putExtra(BlackoutOverlayActivity.EXTRA_DURATION_SECONDS, durationSeconds)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            REQ_FALLBACK_FULLSCREEN,
            fullScreenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, CHANNEL_WARNING)
            .setContentTitle("JAM 20 – Rest Your Eyes (20s)")
            .setContentText("Look at something 20 feet away.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setAutoCancel(true)
            .build()

        nm.notify(NOTIF_ID_FALLBACK_BLACKOUT, notification)
        try {
            startActivity(fullScreenIntent)
        } catch (_: Exception) {
            // Full-screen intent notification handles display on Android 10+ background launches
        }
    }

    private fun cancelFallbackNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIF_ID_FALLBACK_BLACKOUT)
    }

    private fun startNextFreshCycle() {
        warningSentForCycle = false
        twentyMinNotifSentForCycle = false
        isWaitingPostNotification = false
        isPostNotifGraceActive = false
        val nextTotal = (prefs.workIntervalMinutes * 60).coerceAtLeast(60)
        latestRemainingSeconds = nextTotal
        scheduleCycleEndingAfter(nextTotal * 1000L)
        updateForegroundNotification(nextTotal, false)
        broadcastTimerState(nextTotal, false)
    }

    private fun scheduleAlarm(delayMs: Long, actionName: String, requestCode: Int) {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(this, AlarmTriggerReceiver::class.java).apply {
            action = actionName
        }
        val pi = PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val triggerAt = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1000L)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        } catch (_: Exception) {
            // Fallback to active Handler ticker if OEM restricts AlarmManager
        }
    }

    private fun cancelAlarm(requestCode: Int, actionName: String) {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(this, AlarmTriggerReceiver::class.java).apply {
            action = actionName
        }
        val pi = PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    private fun cancelAllAlarms() {
        cancelAlarm(REQ_ALARM_20MIN, ACTION_ALARM_20MIN_COMPLETE)
        cancelAlarm(REQ_ALARM_BLACKOUT, ACTION_ALARM_LAUNCH_BLACKOUT)
        cancelAlarm(REQ_ALARM_RESTART, ACTION_ALARM_RESTART_SERVICE)
    }

    private fun enqueueDriveSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DriveSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueueUniqueWork(
            "jam20_drive_sync",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    private fun registerScreenStateReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)

            val serviceChannel = NotificationChannel(
                CHANNEL_SERVICE,
                "JAM 20 Active Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent status notification while JAM 20 runs in the background"
            }

            val warningChannel = NotificationChannel(
                CHANNEL_WARNING,
                "JAM 20 Break Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "20-minute completion heads-up alert before each 20-second blackout eye break"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 300, 120, 300)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .build()
                )
            }

            nm.createNotificationChannel(serviceChannel)
            nm.createNotificationChannel(warningChannel)
        }
    }

    private fun buildForegroundNotification(remainingSeconds: Int, isGrace: Boolean): Notification {
        val openDashboardIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, BreakForegroundService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val mins = remainingSeconds / 60
        val secs = remainingSeconds % 60
        val countdown = String.format(Locale.US, "%02d:%02d", mins, secs)
        val statusText = if (isGrace) {
            "20 minutes complete! Screen turning black in 5s..."
        } else {
            "Running in background · Next break in $countdown"
        }

        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setContentTitle("JAM 20 Active")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(openDashboardIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateForegroundNotification(remainingSeconds: Int, isGrace: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID_FOREGROUND, buildForegroundNotification(remainingSeconds, isGrace))
    }

    private fun sendPreBreakWarningNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = NotificationCompat.Builder(this, CHANNEL_WARNING)
            .setContentTitle("JAM 20 – Eye Break in 1 Minute")
            .setContentText("Your 20-minute session is almost complete. Get ready to rest your eyes.")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)

        if (prefs.soundAndVibrationEnabled) {
            builder.setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
            builder.setVibrate(longArrayOf(0, 250, 120, 250))
        } else {
            builder.setSilent(true)
        }

        nm.notify(NOTIF_ID_WARNING, builder.build())
    }

    private fun send20MinuteBreakNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = NotificationCompat.Builder(this, CHANNEL_WARNING)
            .setContentTitle("JAM 20 – 20 Minutes Complete!")
            .setContentText("Time for your 20-second eye break. Screen will turn black in 5 seconds...")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)

        if (prefs.soundAndVibrationEnabled) {
            builder.setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
            builder.setVibrate(longArrayOf(0, 300, 120, 300))
        } else {
            builder.setSilent(true)
        }

        nm.notify(NOTIF_ID_20MIN_ALERT, builder.build())
    }

    private fun sendMissingOverlayPermissionNotification() {
        val settingsIntent = PendingIntent.getActivity(
            this,
            102,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, CHANNEL_WARNING)
            .setContentTitle("JAM 20 Permission Required")
            .setContentText("Enable 'Display over other apps' in Android Settings to show the 20s blackout.")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentIntent(settingsIntent)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_ID_PERMISSION, notification)
    }

    private fun cancelWarningNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIF_ID_WARNING)
        nm.cancel(NOTIF_ID_20MIN_ALERT)
    }

    private fun broadcastTimerState(remainingSeconds: Int, isGrace: Boolean) {
        val update = Intent(ACTION_TIMER_TICK).apply {
            setPackage(packageName)
            putExtra(EXTRA_IS_ACTIVE, isServiceRunning.get())
            putExtra(EXTRA_IS_POST_NOTIF_GRACE, isGrace)
            putExtra(EXTRA_REMAINING_SECONDS, remainingSeconds)
            putExtra(EXTRA_COMPLETED_BREAKS, prefs.totalCompletedBreaks)
            putExtra(EXTRA_TODAY_SCREEN_SECONDS, repository.getTodayScreenSeconds())
        }
        sendBroadcast(update)
    }

    override fun onDestroy() {
        isServiceRunning.set(false)
        tickerScheduled = false
        mainHandler.removeCallbacks(secondTicker)
        mainHandler.removeCallbacks(launchBlackoutRunnable)
        overlayController.dismiss()
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {}
            receiverRegistered = false
        }
        // If system killed service unexpectedly while user still has JAM 20 enabled, restart it
        if (prefs.isServiceEnabled) {
            scheduleAlarm(1500L, ACTION_ALARM_RESTART_SERVICE, REQ_ALARM_RESTART)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_SERVICE = "jam20_service_channel"
        const val CHANNEL_WARNING = "jam20_warning_channel"

        const val NOTIF_ID_FOREGROUND = 2001
        const val NOTIF_ID_WARNING = 2002
        const val NOTIF_ID_PERMISSION = 2003
        const val NOTIF_ID_20MIN_ALERT = 2004
        const val NOTIF_ID_FALLBACK_BLACKOUT = 2005

        private const val REQ_ALARM_20MIN = 3001
        private const val REQ_ALARM_BLACKOUT = 3002
        private const val REQ_ALARM_RESTART = 3003
        private const val REQ_FALLBACK_FULLSCREEN = 3004

        const val POST_NOTIFICATION_DELAY_MS = 5_000L

        const val ACTION_START_SERVICE = "com.research.ocula20.ACTION_START_SERVICE"
        const val ACTION_STOP_SERVICE = "com.research.ocula20.ACTION_STOP_SERVICE"
        const val ACTION_BOOT_FRESH_START = "com.research.ocula20.ACTION_BOOT_FRESH_START"
        const val ACTION_TEST_OVERLAY = "com.research.ocula20.ACTION_TEST_OVERLAY"
        const val ACTION_TEST_ALERT_THEN_BLACKOUT = "com.research.ocula20.ACTION_TEST_ALERT_THEN_BLACKOUT"
        const val ACTION_ALARM_20MIN_COMPLETE = "com.research.ocula20.ACTION_ALARM_20MIN_COMPLETE"
        const val ACTION_ALARM_LAUNCH_BLACKOUT = "com.research.ocula20.ACTION_ALARM_LAUNCH_BLACKOUT"
        const val ACTION_ALARM_RESTART_SERVICE = "com.research.ocula20.ACTION_ALARM_RESTART_SERVICE"
        const val ACTION_FALLBACK_BREAK_COMPLETE = "com.research.ocula20.ACTION_FALLBACK_BREAK_COMPLETE"

        const val EXTRA_BREAK_START_MS = "extra_break_start_ms"
        const val EXTRA_BREAK_DURATION_SEC = "extra_break_duration_sec"

        const val ACTION_TIMER_TICK = "com.research.ocula20.ACTION_TIMER_TICK"
        const val EXTRA_IS_ACTIVE = "extra_is_active"
        const val EXTRA_IS_POST_NOTIF_GRACE = "extra_is_post_notif_grace"
        const val EXTRA_REMAINING_SECONDS = "extra_remaining_seconds"
        const val EXTRA_COMPLETED_BREAKS = "extra_completed_breaks"
        const val EXTRA_TODAY_SCREEN_SECONDS = "extra_today_screen_seconds"

        val isServiceRunning = AtomicBoolean(false)

        @Volatile
        var isPostNotifGraceActive: Boolean = false
            private set

        @Volatile
        var latestRemainingSeconds: Int = Jam20Preferences.DEFAULT_WORK_MINUTES * 60
            private set
    }
}

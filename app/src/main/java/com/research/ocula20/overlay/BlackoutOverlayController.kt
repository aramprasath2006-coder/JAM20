package com.research.ocula20.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Displays a pure-black (#000000) full-screen overlay directly ABOVE EVERY open application
 * and browser tab (YouTube, Chrome, Instagram, WhatsApp, Games, Home Screen, etc.)
 * for exactly 20 seconds with a 20 -> 1 reverse countdown.
 *
 * Uses applicationContext WindowManager + TYPE_APPLICATION_OVERLAY + PixelFormat.TRANSLUCENT
 * on the Main Looper for universal compatibility across Samsung, Xiaomi, Vivo, Oppo, Realme,
 * OnePlus, and Pixel devices (Android 6–15).
 *
 * Uses FLAG_NOT_FOCUSABLE so dismissing the overlay reveals the exact underlying app
 * immediately without redirecting to JAM 20.
 */
class BlackoutOverlayController(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isShowing = AtomicBoolean(false)
    private var overlayView: LinearLayout? = null
    private var countdownTimer: CountDownTimer? = null

    fun isOverlayVisible(): Boolean = isShowing.get()

    fun show(
        durationSeconds: Int,
        onComplete: (attendedSeconds: Int, completed: Boolean) -> Unit
    ): Boolean {
        if (!Settings.canDrawOverlays(appContext)) {
            return false
        }
        if (!isShowing.compareAndSet(false, true)) {
            return true // Prevent duplicate overlays
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return attachOverlayOnMainThread(durationSeconds, onComplete)
        }

        var attached = false
        val latch = java.util.concurrent.CountDownLatch(1)
        mainHandler.post {
            attached = attachOverlayOnMainThread(durationSeconds, onComplete)
            latch.countDown()
        }
        try {
            latch.await(1500L, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Exception) {}
        return attached
    }

    private fun attachOverlayOnMainThread(
        durationSeconds: Int,
        onComplete: (attendedSeconds: Int, completed: Boolean) -> Unit
    ): Boolean {
        val root = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(48, 96, 48, 96)
            keepScreenOn = true
            // Consume touches during the 20s eye rest so taps do not hit the app underneath
            isClickable = true
            isFocusable = false
        }

        val brandText = TextView(appContext).apply {
            text = "JAM 20"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 16f
            letterSpacing = 0.22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        val countdownText = TextView(appContext).apply {
            text = durationSeconds.toString()
            setTextColor(Color.WHITE)
            textSize = 124f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 36, 0, 28)
        }

        val restTitle = TextView(appContext).apply {
            text = "REST YOUR EYES"
            setTextColor(Color.WHITE)
            textSize = 20f
            letterSpacing = 0.14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        val restSubtitle = TextView(appContext).apply {
            text = "Look at something 20 feet away."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 0)
        }

        root.addView(brandText)
        root.addView(countdownText)
        root.addView(restTitle)
        root.addView(restSubtitle)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        @Suppress("DEPRECATION")
        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            overlayView = root
            windowManager.addView(root, params)
            hideSystemBars(root)
        } catch (_: Exception) {
            isShowing.set(false)
            overlayView = null
            return false
        }

        countdownTimer = object : CountDownTimer(durationSeconds * 1000L, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val secLeft = ((millisUntilFinished + 999L) / 1000L).toInt().coerceAtLeast(1)
                countdownText.text = secLeft.toString()
            }

            override fun onFinish() {
                dismiss()
                onComplete(durationSeconds, true)
            }
        }.start()

        return true
    }

    fun dismiss() {
        val cleanup = {
            countdownTimer?.cancel()
            countdownTimer = null
            overlayView?.let { view ->
                try {
                    windowManager.removeViewImmediate(view)
                } catch (_: Exception) {
                    try {
                        windowManager.removeView(view)
                    } catch (_: Exception) {}
                }
            }
            overlayView = null
            isShowing.set(false)
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            cleanup()
        } else {
            mainHandler.post { cleanup() }
        }
    }

    private fun hideSystemBars(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.windowInsetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            view.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }
}

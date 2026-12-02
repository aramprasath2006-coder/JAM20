package com.research.ocula20.overlay

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.research.ocula20.service.BreakForegroundService

/**
 * Automatic full-screen blackout fallback activity used if a strict OEM ROM blocks
 * WindowManager.addView() over full-screen video/games or if overlay permission is revoked.
 * Configured with taskAffinity="" and excludeFromRecents="true" so finishing drops the user
 * straight back into YouTube / Chrome / Instagram / WhatsApp (never JAM 20 home).
 */
class BlackoutOverlayActivity : AppCompatActivity() {

    private var countdownTimer: CountDownTimer? = null
    private var breakDurationSeconds: Int = 20
    private var breakStartMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        breakDurationSeconds = intent.getIntExtra(EXTRA_DURATION_SECONDS, 20).coerceAtLeast(5)
        breakStartMs = System.currentTimeMillis()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(48, 96, 48, 96)
            keepScreenOn = true
        }

        val brandText = TextView(this).apply {
            text = "JAM 20"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 16f
            letterSpacing = 0.22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        val countdownText = TextView(this).apply {
            text = breakDurationSeconds.toString()
            setTextColor(Color.WHITE)
            textSize = 124f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 36, 0, 28)
        }

        val restTitle = TextView(this).apply {
            text = "REST YOUR EYES"
            setTextColor(Color.WHITE)
            textSize = 20f
            letterSpacing = 0.14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        val restSubtitle = TextView(this).apply {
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
        setContentView(root)
        hideSystemBars(root)

        // Keep eyes resting during the full 20-second blackout
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Intentionally ignore back press until countdown completes
            }
        })

        countdownTimer = object : CountDownTimer(breakDurationSeconds * 1000L, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val secLeft = ((millisUntilFinished + 999L) / 1000L).toInt().coerceAtLeast(1)
                countdownText.text = secLeft.toString()
            }

            override fun onFinish() {
                notifyServiceBreakCompleted()
                finish()
            }
        }.start()
    }

    private fun notifyServiceBreakCompleted() {
        val doneIntent = Intent(this, BreakForegroundService::class.java).apply {
            action = BreakForegroundService.ACTION_FALLBACK_BREAK_COMPLETE
            putExtra(BreakForegroundService.EXTRA_BREAK_START_MS, breakStartMs)
            putExtra(BreakForegroundService.EXTRA_BREAK_DURATION_SEC, breakDurationSeconds)
        }
        try {
            ContextCompat.startForegroundService(this, doneIntent)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        countdownTimer?.cancel()
        countdownTimer = null
        super.onDestroy()
    }

    private fun hideSystemBars(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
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

    companion object {
        const val EXTRA_DURATION_SECONDS = "extra_duration_seconds"
    }
}

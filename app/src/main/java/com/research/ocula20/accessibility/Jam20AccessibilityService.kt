package com.research.ocula20.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent

/**
 * Lightweight Android-compliant AccessibilityService that observes the active foreground
 * package name without inspecting content or automating third-party UI.
 * Used to verify seamless return to the user's previous application after the 20s blackout.
 */
class Jam20AccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkgName = event.packageName?.toString()
            if (!pkgName.isNullOrBlank() && pkgName != applicationContext.packageName) {
                lastForegroundPackage = pkgName
            }
        }
    }

    override fun onInterrupt() {
        // No active speech/gesture interruption needed
    }

    companion object {
        @Volatile
        var lastForegroundPackage: String? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val expectedComponent = ComponentName(context, Jam20AccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component == expectedComponent) {
                    return true
                }
            }
            return false
        }
    }
}

# JAM 20 – Automatic 20-20-20 Eye Break Android Application

Pre-configured Kotlin Android Studio project for **JAM 20**:
- **Application Name**: `JAM 20`
- **Package Name**: `com.research.ocula20`
- **Participant / Study ID**: `RESEARCH-01`
- **Long-Running Background Service**: `BreakForegroundService.kt` runs continuously with a persistent notification using `SystemClock.elapsedRealtime()` + `AlarmManager` + `stopWithTask="false"` even when switching apps or swiping JAM 20 from Recents
- **20-Minute Alert → Cross-App Blackout Sequence**: At 1 minutes, FIRST sends a heads-up notification with sound & vibration, waits 5 seconds, and THEN draws the pure-black `#000000` 20-second (20 → 1) overlay ABOVE EVERY OPEN APP & TAB (YouTube, Chrome, Instagram, WhatsApp, Games) via `BlackoutOverlayController` + automatic `BlackoutOverlayActivity` full-screen-intent fallback
- **Automatic Return**: Overlay dismisses seamlessly back to the active app without opening JAM 20, then starts the next 1-minute cycle immediately
- **Reboot Behaviour**: Fresh 1-minute cycle after reboot when enabled; stays stopped when manually stopped

## Build Your Installable APK via GitHub Actions (No Android Studio Needed)
1. Create a GitHub repo (public or private) with a `main` branch.
2. Unzip this archive and push all files/folders (`.github/workflows/build-apk.yml`, `app/`, `build.gradle.kts`, `settings.gradle.kts`, etc.) in the same folder structure.
3. Open your repo's **Actions** tab → select **Build JAM 20 Android APK** → click **Run workflow**.
4. Wait 2–3 minutes while GitHub compiles the APK in the cloud.
5. Download the **JAM20-Eye-Break-APK** artifact zip — inside you will find `app-debug.apk`.
6. Transfer `app-debug.apk` to your Android phone, allow **Install unknown apps**, install JAM 20, grant **Display over other apps**, and tap **Start Service**.

## Android OEM Reliability Notes
- On Xiaomi (MIUI/HyperOS), Vivo, Oppo, Realme, and Samsung devices, set **Battery** to **Unrestricted**, enable **Display over other apps** (and on Xiaomi also enable **Display pop-up windows while running in the background**), and allow **Auto-start** for JAM 20.

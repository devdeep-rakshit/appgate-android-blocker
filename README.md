# AppGate — Android App Blocker

AppGate is a lightweight Android app blocker written in Kotlin that blocks access to selected apps by package name—including when opened from the **Recents** screen.

## How It Works

AppGate uses an Android `AccessibilityService` listening to `TYPE_WINDOW_STATE_CHANGED` and `TYPE_WINDOWS_CHANGED` events. Whenever a blocked package becomes the active foreground window (whether launched from the home screen, a notification, a deep link, or **Recents**), AppGate immediately triggers your chosen block action:

1. **System Launcher (Default)** — Fires `GLOBAL_ACTION_HOME` and launches your default `HOME` launcher intent.
2. **Block Screen** — Opens a fullscreen "App Blocked" screen with a button to return to the home screen.
3. **Press Back** — Performs `GLOBAL_ACTION_BACK` to dismiss the blocked app.

> **Privacy:** AppGate never reads screen text, keystrokes, or network traffic. It only checks the foreground window's package name locally against your blocklist.

## Features

- **Manual package input**: Add or paste any package name (e.g. `com.instagram.android`) with validation.
- **Browse all installed apps**: View every installed app's icon, label, and package name with live search and an optional **Include system apps** toggle.
- **Blocked packages list**: Shows all blocked package names with individual enable/pause switches and one-tap removal.
- **Safety guard**: Prevents accidentally blocking AppGate itself or your default system launcher.
- **Multiple block actions**: Switch instantly between System Launcher, Block Screen, and Press Back.

## Setup on Android

1. Download [`apk/AppGate-debug.apk`](apk/AppGate-debug.apk) directly from this repository (or grab the latest `appgate-debug-apk` artifact from the **Actions** tab).
2. Install the APK on your Android device (Android 8.0 / API 26 or newer).
3. Open **AppGate** and tap **Open Accessibility Settings**.
4. Find **AppGate App Blocker** and turn it **On**.
   - On Android 13+, if sideloaded, you may first need to open **App info → ⋮ → Allow restricted settings**.
5. Add apps by typing a package name or tapping **Browse All Installed Apps**.

## Build Locally

```bash
./gradlew assembleDebug
```

The APK will be generated at:
`app/build/outputs/apk/debug/app-debug.apk`

## Project Structure

- `app/src/main/java/com/appgate/blocker/AppBlockerService.kt` — `AccessibilityService` that intercepts foreground and Recents launches
- `app/src/main/java/com/appgate/blocker/BlockedAppsStore.kt` — `SharedPreferences`-backed blocklist and mode storage
- `app/src/main/java/com/appgate/blocker/MainActivity.kt` — Status dashboard, block mode picker, manual package add, and blocked list
- `app/src/main/java/com/appgate/blocker/InstalledAppsActivity.kt` — Searchable list of all installed packages
- `app/src/main/java/com/appgate/blocker/BlockedActivity.kt` — Fullscreen blocker view for Block Screen mode

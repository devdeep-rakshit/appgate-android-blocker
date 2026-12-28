# AppGate — Android App & Website Blocker

A lightweight, privacy-first Android app & website blocker built in Kotlin to stop distractions, beat social media addiction, and actually get studying done.

**Download APK:** [`apk/AppGate-debug.apk`](apk/AppGate-debug.apk) *(direct raw download from this repo)*

---

## Why I Built This

I'm a **PCM student**, and I was struggling to concentrate on studying. Every time I opened my phone to check one quick thing, I'd end up scrolling instead. Normal app blockers were either too easy to bypass (opening from **Recents**, changing the phone time, or just turning them off) or filled with ads, subscriptions, and shady permissions.

With my **Board exams starting on 16 February**, I had to come up with something strict enough that I couldn't cheat my own rules — and simple enough to live on my phone with zero distractions. So I built **AppGate**.

---

## Privacy First — Zero Data Stealing

AppGate is built to be **100% local and offline-first**:

- **No servers, no APIs, no cloud accounts** — everything lives strictly on your phone (`SharedPreferences`).
- **No data collection or analytics** — zero tracking, zero ads, zero telemetry.
- **Does not read your screen text, messages, or keystrokes** — the `AccessibilityService` only checks the active foreground app's package name against your local list.
- **Local-only Website Blocker** — the built-in DNS VPN (`10.111.222.2/32`) runs completely on your device. Allowed DNS lookups go straight to `1.1.1.1` / `8.8.8.8`, and blocked domains return `NXDOMAIN` locally. No browsing history is ever stored or sent anywhere.

---

## Features

### 1. App Blocking (Including Recents)
- Detects blocked apps when launched from the home screen, notifications, deep links, **or the Recents switcher** using Android's `AccessibilityService`.
- **3 Block Actions**:
  - **System Launcher (Default)** — immediately kicks you back to your home screen.
  - **Block Screen** — shows a fullscreen "App Blocked" screen with a Home button.
  - **Press Back** — performs a system Back action to dismiss the app.
- **Manual package input & full app browser** — paste any package name (even hidden/system apps) or search all installed apps.

### 2. Focus Modes
- **Study Mode** — clean **Allowed Only (Whitelist)** or **Block List (Blacklist)** mode. Keeps calls, emergency, contacts, alarms, keyboard, launcher, and AppGate safe in Whitelist mode.
- **Bedtime Mode** — **Schedule (Auto-Run)** mode to keep distracting apps blocked overnight (supports overnight ranges like `22:00 – 03:00`).
- **Social Media Addiction Mode** — built-in mode pre-loaded with common social media apps and default **Allowed Only** windows (`12:00 – 13:00` and `19:00 – 20:00`), plus the Website Blocker enabled.
- **Custom Modes** — create your own modes with custom package names (manual add or picker), multiple time windows, and optional website blocking.
- **Per-Mode Lockdown** — lock any individual mode for a preset (`30m`, `1h`, `2h`, `4h`, `8h`) or custom **Hours & Minutes**.

### 3. Per-App Time Schedules (Parental Control)
- Add multiple **Allowed Only** and/or **Not Allowed** time windows per app with day-of-week chips and overnight support.
- **Live 5-second foreground watchdog** — if a blocked window starts while you're already inside an app (e.g. `9:59 → 10:00`), AppGate kicks you out automatically within seconds.

### 4. Website Blocker (Local DNS VPN)
- Zero-API, on-device DNS filtering across browsers and apps.
- Pre-loaded with 12 distracting social media & streaming domains (`instagram.com`, `facebook.com`, `tiktok.com`, `twitter.com`, `x.com`, `reddit.com`, `youtube.com`, `snapchat.com`, `pinterest.com`, `threads.net`, `netflix.com`, `twitch.tv`).
- Add/remove any custom domain or restore defaults anytime.

### 5. Tamper-Resistant Lockdown Mode
- Locks all settings, switches, modes, schedules, and website blocker controls while active.
- **PIN Lock** (4–8 digits, SHA-256 hashed) or **Strict Timer** (`30m`, `1h`, `3h`, `8h`, `24h`).
- **Clock-change proof** — uses Android's monotonic uptime clock (`SystemClock.elapsedRealtime()`) + `BOOT_COUNT`, so moving the phone's date/time forward won't unlock it.
- Optional **Also block Android Settings during lockdown** (supports Android, OriginOS/vivo/iQOO, and ColorOS/Oplus Settings & package installers).

### 6. App Protection & Reliability
- **Prevent Uninstall (Device Admin)** — blocks deleting AppGate until Device Admin is turned off.
- **Hide from App Drawer** — removes AppGate's icon from the launcher; reopen anytime via **Settings → Accessibility → AppGate App Blocker → More AppGate App Blocker settings**.
- **Keep-Alive Service & Battery Helper** — silent foreground service (`START_STICKY`), auto-restart on boot/update, and direct Battery Optimization / App Info shortcuts for aggressive OEMs (OriginOS / ColorOS / Realme UI / MIUI).
- **Dark Mode** — Material 3 `DayNight` theme with a **System / Light / Dark** picker.

---

## Setup on Android

1. Download [`apk/AppGate-debug.apk`](apk/AppGate-debug.apk) (or grab the latest build from the **Actions** tab).
2. Install on Android 8.0+ (API 26+).
3. Open **AppGate** → tap **Open Accessibility Settings** → enable **AppGate App Blocker**.
   - On Android 13+, if sideloaded, you may first need **App info → ⋮ → Allow restricted settings**.
4. Tap **Keep Alive (Battery)** to disable battery optimization so your phone doesn't kill the service in the background.
5. Configure **Manage Modes**, **Website Blocker**, or individual blocked packages.

> **Tip for Website Blocker:** If a blocked site still loads in Chrome, go to **Chrome Settings → Privacy and security → Use secure DNS** and turn it off so Chrome uses Android's DNS filter.

---

## Build Locally

```bash
./gradlew assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`

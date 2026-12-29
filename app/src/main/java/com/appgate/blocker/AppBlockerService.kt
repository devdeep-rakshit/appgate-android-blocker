package com.appgate.blocker

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Calendar

class AppBlockerService : AccessibilityService() {

    private lateinit var store: BlockedAppsStore

    @Volatile
    private var activeBlockedPackages: Set<String> = emptySet()

    @Volatile
    private var appSchedules: Map<String, List<TimeWindowRule>> = emptyMap()

    @Volatile
    private var masterEnabled: Boolean = true

    @Volatile
    private var blockMode: BlockMode = BlockMode.HOME_LAUNCHER

    @Volatile
    private var defaultLauncherPackage: String? = null

    @Volatile
    private var activeFocusMode: FocusMode? = null

    @Volatile
    private var scheduledFocusModes: List<FocusMode> = emptyList()

    private var lastBlockedPackage: String? = null
    private var lastBlockTimestamp: Long = 0L
    private var lastWindowsCheckTimestamp: Long = 0L

    @Volatile
    private var currentForegroundPackage: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private val scheduleWatchdog = object : Runnable {
        override fun run() {
            val pkg = currentForegroundPackage
            val hasMode = activeFocusMode != null || scheduledFocusModes.isNotEmpty()
            if (masterEnabled && pkg != null && (hasMode || activeBlockedPackages.contains(pkg))) {
                try {
                    checkAndBlock(pkg)
                } catch (_: Throwable) {
                }
                handler.postDelayed(this, SCHEDULE_CHECK_INTERVAL_MS)
            }
        }
    }

    private fun updateForegroundPackage(pkg: String) {
        if (pkg == SYSTEM_UI_PACKAGE) return
        currentForegroundPackage = pkg
        handler.removeCallbacks(scheduleWatchdog)
        val hasMode = activeFocusMode != null || scheduledFocusModes.isNotEmpty()
        if (masterEnabled && (hasMode || activeBlockedPackages.contains(pkg))) {
            handler.postDelayed(scheduleWatchdog, SCHEDULE_CHECK_INTERVAL_MS)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        reloadConfig()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = BlockedAppsStore(this)
        store.prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        reloadConfig()
        if (masterEnabled) {
            KeepAliveService.start(this)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(scheduleWatchdog)
        if (::store.isInitialized) {
            store.prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        }
        super.onDestroy()
    }

    private fun reloadConfig() {
        masterEnabled = store.isMasterEnabled
        blockMode = store.blockMode
        activeBlockedPackages = store.getActiveBlockedPackages()
        appSchedules = store.getAllSchedules()
        activeFocusMode = store.getActiveFocusMode()
        scheduledFocusModes = store.getFocusModes().filter {
            it.scheduleEnabled && it.scheduleRules.any { r -> r.enabled }
        }
        defaultLauncherPackage = BlockedAppsStore.getDefaultLauncherPackage(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !masterEnabled) return

        try {
            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    val pkg = event.packageName?.toString() ?: return
                    updateForegroundPackage(pkg)
                    checkAndBlock(pkg)
                }
                AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastWindowsCheckTimestamp < WINDOWS_CHECK_THROTTLE_MS) return
                    lastWindowsCheckTimestamp = now

                    val appWindows = windows
                        ?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                        .orEmpty()
                    for (win in appWindows) {
                        val root = win.root
                        val pkg = root?.packageName?.toString()
                        @Suppress("DEPRECATION")
                        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                            root?.recycle()
                        }
                        if (pkg != null) {
                            if (win.isActive) {
                                updateForegroundPackage(pkg)
                            }
                            if (checkAndBlock(pkg)) {
                                break
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Avoid crashing the AccessibilityService on OEM-specific window quirks
        }
    }

    private fun shouldModeBlockPackage(mode: FocusMode, pkg: String, now: Calendar): Boolean {
        if (!mode.shouldEnforceNow(now)) return false
        return when (mode.type) {
            FocusModeType.WHITELIST -> {
                if (pkg in BlockedAppsStore.ESSENTIAL_SAFE_PACKAGES) false
                else if (pkg in BlockedAppsStore.SETTINGS_PACKAGES) false
                else !mode.packages.contains(pkg)
            }
            FocusModeType.BLACKLIST -> mode.packages.contains(pkg)
        }
    }

    private fun checkAndBlock(pkg: String): Boolean {
        // Never block AppGate itself, system UI, or the default system launcher
        if (pkg == packageName || pkg == SYSTEM_UI_PACKAGE) return false
        if (defaultLauncherPackage != null && pkg == defaultLauncherPackage) return false

        val nowCal = Calendar.getInstance()

        val lockdownBlocksSettings =
            pkg in BlockedAppsStore.SETTINGS_PACKAGES &&
                ::store.isInitialized &&
                store.isLockdownActive() &&
                store.lockdownBlockSettings

        val focusMode = activeFocusMode
        val shouldBlock = when {
            lockdownBlocksSettings -> true
            focusMode != null && shouldModeBlockPackage(focusMode, pkg, nowCal) -> true
            scheduledFocusModes.any { shouldModeBlockPackage(it, pkg, nowCal) } -> true
            activeBlockedPackages.contains(pkg) -> {
                val rules = appSchedules[pkg].orEmpty()
                BlockedAppsStore.shouldBlockByRules(rules, nowCal)
            }
            else -> false
        }

        if (!shouldBlock) return false

        val now = SystemClock.elapsedRealtime()
        if (pkg == lastBlockedPackage && (now - lastBlockTimestamp) < BLOCK_COOLDOWN_MS) {
            return true
        }
        lastBlockedPackage = pkg
        lastBlockTimestamp = now

        try {
            when (blockMode) {
                BlockMode.HOME_LAUNCHER -> {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    BlockedAppsStore.openHomeLauncher(this)
                }
                BlockMode.BLOCK_SCREEN -> {
                    // Send the blocked app to background first so it cannot stay accessible
                    // behind a mini-windowed or floating Block Screen
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    val intent = Intent(this, BlockedActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                        )
                        putExtra(BlockedActivity.EXTRA_BLOCKED_PACKAGE, pkg)
                    }
                    startActivity(intent)
                }
                BlockMode.BACK_ACTION -> {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            }
        } catch (_: Throwable) {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
        return true
    }

    override fun onInterrupt() {
        // No-op
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val BLOCK_COOLDOWN_MS = 350L
        private const val WINDOWS_CHECK_THROTTLE_MS = 400L
        private const val SCHEDULE_CHECK_INTERVAL_MS = 5_000L

        fun isServiceEnabled(context: Context): Boolean {
            val expected = ComponentName(context, AppBlockerService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val componentNameString = splitter.next()
                val enabled = ComponentName.unflattenFromString(componentNameString)
                if (enabled != null && enabled == expected) {
                    return true
                }
            }
            return false
        }
    }
}

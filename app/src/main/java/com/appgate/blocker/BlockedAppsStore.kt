package com.appgate.blocker

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.UUID

enum class BlockMode(val key: String) {
    HOME_LAUNCHER("home_launcher"),
    BLOCK_SCREEN("block_screen"),
    BACK_ACTION("back_action");

    companion object {
        fun fromKey(key: String?): BlockMode {
            return entries.firstOrNull { it.key == key } ?: HOME_LAUNCHER
        }
    }
}

enum class ThemeMode(val key: String, val nightMode: Int) {
    SYSTEM("system", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
    LIGHT("light", AppCompatDelegate.MODE_NIGHT_NO),
    DARK("dark", AppCompatDelegate.MODE_NIGHT_YES);

    companion object {
        fun fromKey(key: String?): ThemeMode {
            return entries.firstOrNull { it.key == key } ?: SYSTEM
        }
    }
}

enum class LockdownType(val key: String) {
    NONE("none"),
    PIN("pin"),
    TIMER("timer");

    companion object {
        fun fromKey(key: String?): LockdownType {
            return entries.firstOrNull { it.key == key } ?: NONE
        }
    }
}

enum class ScheduleRuleType(val key: String) {
    ALLOW("allow"),
    BLOCK("block");

    companion object {
        fun fromKey(key: String?): ScheduleRuleType {
            return entries.firstOrNull { it.key == key } ?: BLOCK
        }
    }
}

data class TimeWindowRule(
    val id: String = UUID.randomUUID().toString(),
    val type: ScheduleRuleType,
    val startMinutes: Int,
    val endMinutes: Int,
    val days: Set<Int> = ALL_DAYS,
    val enabled: Boolean = true
) {
    fun matches(calendar: Calendar): Boolean {
        if (!enabled || days.isEmpty()) return false
        val currentMin = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        val currentDay = calendar.get(Calendar.DAY_OF_WEEK)
        val prevDay = if (currentDay == Calendar.SUNDAY) Calendar.SATURDAY else currentDay - 1

        return when {
            startMinutes == endMinutes -> currentDay in days
            startMinutes < endMinutes -> currentDay in days && currentMin in startMinutes until endMinutes
            else -> {
                // Overnight window (e.g. 22:00 – 06:00)
                (currentDay in days && currentMin >= startMinutes) ||
                    (prevDay in days && currentMin < endMinutes)
            }
        }
    }

    fun formatTimeRange(): String {
        return "${formatMinutes(startMinutes)} – ${formatMinutes(endMinutes)}"
    }

    fun formatDaysSummary(): String {
        if (days.size == 7) return "Every day"
        val weekdays = setOf(
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY
        )
        val weekends = setOf(Calendar.SATURDAY, Calendar.SUNDAY)
        if (days == weekdays) return "Mon–Fri"
        if (days == weekends) return "Sat–Sun"

        val ordered = listOf(
            Calendar.MONDAY to "Mon",
            Calendar.TUESDAY to "Tue",
            Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu",
            Calendar.FRIDAY to "Fri",
            Calendar.SATURDAY to "Sat",
            Calendar.SUNDAY to "Sun"
        )
        return ordered.filter { it.first in days }.joinToString(", ") { it.second }
    }

    fun toJson(): JSONObject {
        val daysArr = JSONArray()
        days.sorted().forEach { daysArr.put(it) }
        return JSONObject().apply {
            put("id", id)
            put("type", type.key)
            put("startMinutes", startMinutes)
            put("endMinutes", endMinutes)
            put("days", daysArr)
            put("enabled", enabled)
        }
    }

    companion object {
        val ALL_DAYS: Set<Int> = setOf(
            Calendar.SUNDAY,
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY
        )

        fun formatMinutes(totalMinutes: Int): String {
            val h = (totalMinutes / 60) % 24
            val m = totalMinutes % 60
            return String.format(Locale.getDefault(), "%02d:%02d", h, m)
        }

        fun fromJson(obj: JSONObject): TimeWindowRule {
            val daysSet = mutableSetOf<Int>()
            val daysArr = obj.optJSONArray("days")
            if (daysArr != null) {
                for (i in 0 until daysArr.length()) {
                    daysSet.add(daysArr.optInt(i))
                }
            }
            if (daysSet.isEmpty()) {
                daysSet.addAll(ALL_DAYS)
            }
            return TimeWindowRule(
                id = obj.optString("id", UUID.randomUUID().toString()),
                type = ScheduleRuleType.fromKey(obj.optString("type")),
                startMinutes = obj.optInt("startMinutes", 9 * 60).coerceIn(0, 1439),
                endMinutes = obj.optInt("endMinutes", 17 * 60).coerceIn(0, 1439),
                days = daysSet,
                enabled = obj.optBoolean("enabled", true)
            )
        }
    }
}

enum class FocusModeType(val key: String) {
    WHITELIST("whitelist"),
    BLACKLIST("blacklist");

    companion object {
        fun fromKey(key: String?): FocusModeType {
            return entries.firstOrNull { it.key == key } ?: WHITELIST
        }
    }
}

data class FocusMode(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: FocusModeType,
    val packages: Set<String> = emptySet(),
    val isBuiltIn: Boolean = false,
    val blockWebsites: Boolean = false,
    val scheduleEnabled: Boolean = false,
    val scheduleRules: List<TimeWindowRule> = emptyList(),
    val lockdownUntilMillis: Long = 0L,
    val lockdownDurationMillis: Long = 0L,
    val lockdownStartElapsed: Long = -1L,
    val lockdownBootCount: Int = -1
) {
    /**
     * Evaluates whether this mode's rules should actively block right now based on its schedule.
     * - If scheduleRules is empty -> mode is active whenever manually turned on.
     * - If scheduleRules has active rules -> uses BlockedAppsStore.shouldBlockByRules(rules, now):
     *     * Only ALLOW rules -> blocked outside those windows, allowed during them.
     *     * Only BLOCK rules -> blocked during those windows, allowed otherwise.
     *     * Both -> BLOCK overrides ALLOW; outside both is blocked.
     */
    fun shouldEnforceNow(now: Calendar = Calendar.getInstance()): Boolean {
        val activeRules = scheduleRules.filter { it.enabled }
        if (activeRules.isEmpty()) return true
        return BlockedAppsStore.shouldBlockByRules(activeRules, now)
    }

    fun toJson(): JSONObject {
        val pkgArr = JSONArray()
        packages.sorted().forEach { pkgArr.put(it) }
        val rulesArr = JSONArray()
        scheduleRules.forEach { rulesArr.put(it.toJson()) }
        return JSONObject().apply {
            put("id", id)
            put("name", name)
            put("type", type.key)
            put("packages", pkgArr)
            put("isBuiltIn", isBuiltIn)
            put("blockWebsites", blockWebsites)
            put("scheduleEnabled", scheduleEnabled)
            put("scheduleRules", rulesArr)
            put("lockdownUntilMillis", lockdownUntilMillis)
            put("lockdownDurationMillis", lockdownDurationMillis)
            put("lockdownStartElapsed", lockdownStartElapsed)
            put("lockdownBootCount", lockdownBootCount)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): FocusMode {
            val pkgs = mutableSetOf<String>()
            val pkgArr = obj.optJSONArray("packages")
            if (pkgArr != null) {
                for (i in 0 until pkgArr.length()) {
                    val p = pkgArr.optString(i).trim()
                    if (p.isNotEmpty()) pkgs.add(p)
                }
            }
            val rules = mutableListOf<TimeWindowRule>()
            val rulesArr = obj.optJSONArray("scheduleRules")
            if (rulesArr != null) {
                for (i in 0 until rulesArr.length()) {
                    val rObj = rulesArr.optJSONObject(i) ?: continue
                    rules.add(TimeWindowRule.fromJson(rObj))
                }
            }
            return FocusMode(
                id = obj.optString("id", UUID.randomUUID().toString()),
                name = obj.optString("name", "Custom Mode"),
                type = FocusModeType.fromKey(obj.optString("type")),
                packages = pkgs,
                isBuiltIn = obj.optBoolean("isBuiltIn", false),
                blockWebsites = obj.optBoolean("blockWebsites", false),
                scheduleEnabled = obj.optBoolean("scheduleEnabled", false),
                scheduleRules = rules,
                lockdownUntilMillis = obj.optLong("lockdownUntilMillis", 0L),
                lockdownDurationMillis = obj.optLong("lockdownDurationMillis", 0L),
                lockdownStartElapsed = obj.optLong("lockdownStartElapsed", -1L),
                lockdownBootCount = obj.optInt("lockdownBootCount", -1)
            )
        }
    }
}

class BlockedAppsStore(context: Context) {

    private val appContext = context.applicationContext
    val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isMasterEnabled: Boolean
        get() = prefs.getBoolean(KEY_MASTER_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_MASTER_ENABLED, value).apply()
        }

    var blockMode: BlockMode
        get() = BlockMode.fromKey(prefs.getString(KEY_BLOCK_MODE, BlockMode.HOME_LAUNCHER.key))
        set(value) {
            prefs.edit().putString(KEY_BLOCK_MODE, value.key).apply()
        }

    var themeMode: ThemeMode
        get() = ThemeMode.fromKey(prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.key))
        set(value) {
            prefs.edit().putString(KEY_THEME_MODE, value.key).apply()
        }

    // --- Lockdown Mode ---

    val lockdownType: LockdownType
        get() {
            val type = LockdownType.fromKey(prefs.getString(KEY_LOCKDOWN_TYPE, LockdownType.NONE.key))
            if (type == LockdownType.TIMER && getLockdownRemainingMillisInternal() <= 0L) {
                clearLockdown()
                return LockdownType.NONE
            }
            return type
        }

    val lockdownUntilMillis: Long
        get() = prefs.getLong(KEY_LOCKDOWN_UNTIL, 0L)

    val lockdownBlockSettings: Boolean
        get() = prefs.getBoolean(KEY_LOCKDOWN_BLOCK_SETTINGS, false)

    fun isLockdownActive(): Boolean {
        return lockdownType != LockdownType.NONE
    }

    private fun getCurrentBootCount(): Int {
        return try {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) {
            -1
        }
    }

    private fun getLockdownRemainingMillisInternal(): Long {
        val savedDuration = prefs.getLong(KEY_LOCKDOWN_DURATION, 0L)
        val startElapsed = prefs.getLong(KEY_LOCKDOWN_START_ELAPSED, -1L)
        val savedBootCount = prefs.getInt(KEY_LOCKDOWN_BOOT_COUNT, -1)
        val currentBootCount = getCurrentBootCount()
        val nowElapsed = SystemClock.elapsedRealtime()

        // Legacy fallback if upgrading from an older version without monotonic fields
        if (savedDuration <= 0L || startElapsed < 0L) {
            return (lockdownUntilMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        }

        val sameBoot = (savedBootCount == -1 && nowElapsed >= startElapsed) ||
            (savedBootCount != -1 && savedBootCount == currentBootCount && nowElapsed >= startElapsed)

        if (sameBoot) {
            val elapsed = (nowElapsed - startElapsed).coerceAtLeast(0L)
            return (savedDuration - elapsed).coerceAtLeast(0L)
        }

        // Phone rebooted: re-anchor to the new boot using the previously stored wall-clock target
        val wallRemaining = (lockdownUntilMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        if (wallRemaining > 0L) {
            val clampedRemaining = wallRemaining.coerceAtMost(savedDuration)
            prefs.edit()
                .putLong(KEY_LOCKDOWN_DURATION, clampedRemaining)
                .putLong(KEY_LOCKDOWN_START_ELAPSED, nowElapsed)
                .putInt(KEY_LOCKDOWN_BOOT_COUNT, currentBootCount)
                .apply()
            return clampedRemaining
        }
        return 0L
    }

    fun getLockdownRemainingMillis(): Long {
        val type = LockdownType.fromKey(prefs.getString(KEY_LOCKDOWN_TYPE, LockdownType.NONE.key))
        if (type != LockdownType.TIMER) return 0L
        return getLockdownRemainingMillisInternal()
    }

    fun formatRemainingLockdown(): String {
        val remaining = getLockdownRemainingMillis()
        val totalMinutes = ((remaining + 59_999L) / 60_000L).coerceAtLeast(1L)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
            hours > 0 -> "${hours}h"
            else -> "${minutes}m"
        }
    }

    fun enablePinLockdown(pin: String, blockSettings: Boolean) {
        prefs.edit()
            .putString(KEY_LOCKDOWN_TYPE, LockdownType.PIN.key)
            .putString(KEY_LOCKDOWN_PIN_HASH, hashPin(pin))
            .putLong(KEY_LOCKDOWN_UNTIL, 0L)
            .putLong(KEY_LOCKDOWN_DURATION, 0L)
            .putLong(KEY_LOCKDOWN_START_ELAPSED, -1L)
            .putInt(KEY_LOCKDOWN_BOOT_COUNT, -1)
            .putBoolean(KEY_LOCKDOWN_BLOCK_SETTINGS, blockSettings)
            .putBoolean(KEY_MASTER_ENABLED, true)
            .apply()
    }

    fun enableTimerLockdown(durationMillis: Long, blockSettings: Boolean) {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = getCurrentBootCount()
        prefs.edit()
            .putString(KEY_LOCKDOWN_TYPE, LockdownType.TIMER.key)
            .putLong(KEY_LOCKDOWN_UNTIL, nowWall + durationMillis)
            .putLong(KEY_LOCKDOWN_DURATION, durationMillis)
            .putLong(KEY_LOCKDOWN_START_ELAPSED, nowElapsed)
            .putInt(KEY_LOCKDOWN_BOOT_COUNT, bootCount)
            .putBoolean(KEY_LOCKDOWN_BLOCK_SETTINGS, blockSettings)
            .putBoolean(KEY_MASTER_ENABLED, true)
            .apply()
    }

    fun unlockWithPin(pin: String): Boolean {
        if (lockdownType != LockdownType.PIN) return false
        val savedHash = prefs.getString(KEY_LOCKDOWN_PIN_HASH, null) ?: return false
        return if (savedHash == hashPin(pin)) {
            clearLockdown()
            true
        } else {
            false
        }
    }

    private fun clearLockdown() {
        prefs.edit()
            .putString(KEY_LOCKDOWN_TYPE, LockdownType.NONE.key)
            .putLong(KEY_LOCKDOWN_UNTIL, 0L)
            .putLong(KEY_LOCKDOWN_DURATION, 0L)
            .putLong(KEY_LOCKDOWN_START_ELAPSED, -1L)
            .putInt(KEY_LOCKDOWN_BOOT_COUNT, -1)
            .putBoolean(KEY_LOCKDOWN_BLOCK_SETTINGS, false)
            .apply()
    }

    // --- Blocked Packages ---

    fun getBlockedPackages(): Set<String> {
        return prefs.getStringSet(KEY_BLOCKED_PACKAGES, emptySet())?.toSet() ?: emptySet()
    }

    fun getPausedPackages(): Set<String> {
        return prefs.getStringSet(KEY_PAUSED_PACKAGES, emptySet())?.toSet() ?: emptySet()
    }

    fun getActiveBlockedPackages(): Set<String> {
        val blocked = getBlockedPackages()
        val paused = getPausedPackages()
        return blocked - paused
    }

    fun isPackageBlocked(packageName: String): Boolean {
        return getBlockedPackages().contains(packageName)
    }

    fun isPackageRuleEnabled(packageName: String): Boolean {
        return !getPausedPackages().contains(packageName)
    }

    fun addPackage(rawPackageName: String): Boolean {
        val pkg = rawPackageName.trim()
        if (pkg.isEmpty()) return false
        val updated = getBlockedPackages().toMutableSet()
        val added = updated.add(pkg)
        if (added) {
            prefs.edit().putStringSet(KEY_BLOCKED_PACKAGES, updated).apply()
        }
        return added
    }

    fun removePackage(packageName: String) {
        val updatedBlocked = getBlockedPackages().toMutableSet()
        val updatedPaused = getPausedPackages().toMutableSet()
        updatedBlocked.remove(packageName)
        updatedPaused.remove(packageName)

        val allSchedules = loadAllSchedulesJson()
        allSchedules.remove(packageName)

        prefs.edit()
            .putStringSet(KEY_BLOCKED_PACKAGES, updatedBlocked)
            .putStringSet(KEY_PAUSED_PACKAGES, updatedPaused)
            .putString(KEY_APP_SCHEDULES, allSchedules.toString())
            .apply()
    }

    fun setPackageRuleEnabled(packageName: String, enabled: Boolean) {
        val updatedPaused = getPausedPackages().toMutableSet()
        if (enabled) {
            updatedPaused.remove(packageName)
        } else {
            updatedPaused.add(packageName)
        }
        prefs.edit().putStringSet(KEY_PAUSED_PACKAGES, updatedPaused).apply()
    }

    // --- Per-App Time Schedules ---

    private fun loadAllSchedulesJson(): JSONObject {
        val raw = prefs.getString(KEY_APP_SCHEDULES, null) ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    fun getAllSchedules(): Map<String, List<TimeWindowRule>> {
        val root = loadAllSchedulesJson()
        val map = mutableMapOf<String, List<TimeWindowRule>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val pkg = keys.next()
            val arr = root.optJSONArray(pkg) ?: continue
            val list = mutableListOf<TimeWindowRule>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(TimeWindowRule.fromJson(obj))
            }
            map[pkg] = list
        }
        return map
    }

    fun getRulesForPackage(packageName: String): List<TimeWindowRule> {
        val root = loadAllSchedulesJson()
        val arr = root.optJSONArray(packageName) ?: return emptyList()
        val list = mutableListOf<TimeWindowRule>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(TimeWindowRule.fromJson(obj))
        }
        return list.sortedWith(compareBy({ it.startMinutes }, { it.endMinutes }))
    }

    fun saveRulesForPackage(packageName: String, rules: List<TimeWindowRule>) {
        val root = loadAllSchedulesJson()
        if (rules.isEmpty()) {
            root.remove(packageName)
        } else {
            val arr = JSONArray()
            rules.forEach { arr.put(it.toJson()) }
            root.put(packageName, arr)
        }
        prefs.edit().putString(KEY_APP_SCHEDULES, root.toString()).apply()
    }

    fun addRule(packageName: String, rule: TimeWindowRule) {
        val current = getRulesForPackage(packageName).toMutableList()
        current.add(rule)
        saveRulesForPackage(packageName, current)
    }

    fun removeRule(packageName: String, ruleId: String) {
        val updated = getRulesForPackage(packageName).filterNot { it.id == ruleId }
        saveRulesForPackage(packageName, updated)
    }

    fun setRuleEnabled(packageName: String, ruleId: String, enabled: Boolean) {
        val updated = getRulesForPackage(packageName).map {
            if (it.id == ruleId) it.copy(enabled = enabled) else it
        }
        saveRulesForPackage(packageName, updated)
    }

    // --- Focus Modes (Study, Bedtime, Custom) ---

    var activeFocusModeId: String?
        get() = prefs.getString(KEY_ACTIVE_FOCUS_MODE_ID, null)?.takeIf { it.isNotEmpty() }
        set(value) {
            prefs.edit().putString(KEY_ACTIVE_FOCUS_MODE_ID, value.orEmpty()).apply()
        }

    fun getFocusModes(): List<FocusMode> {
        val raw = prefs.getString(KEY_FOCUS_MODES_JSON, null)
        if (raw.isNullOrBlank()) {
            val defaults = defaultFocusModes()
            saveFocusModes(defaults)
            return defaults
        }
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<FocusMode>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(FocusMode.fromJson(obj))
            }
            if (list.isEmpty()) {
                val defaults = defaultFocusModes()
                saveFocusModes(defaults)
                defaults
            } else {
                var changed = false
                val existingIds = list.map { it.id }.toSet()
                defaultFocusModes().forEach { builtIn ->
                    if (builtIn.id !in existingIds) {
                        list.add(builtIn)
                        changed = true
                    }
                }
                if (changed) saveFocusModes(list)
                list
            }
        } catch (_: Exception) {
            val defaults = defaultFocusModes()
            saveFocusModes(defaults)
            defaults
        }
    }

    fun saveFocusModes(modes: List<FocusMode>) {
        val arr = JSONArray()
        modes.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_FOCUS_MODES_JSON, arr.toString()).apply()
    }

    fun getFocusModeById(id: String?): FocusMode? {
        if (id.isNullOrEmpty()) return null
        return getFocusModes().firstOrNull { it.id == id }
    }

    fun getActiveFocusMode(): FocusMode? {
        return getFocusModeById(activeFocusModeId)
    }

    fun upsertFocusMode(mode: FocusMode) {
        val list = getFocusModes().toMutableList()
        val idx = list.indexOfFirst { it.id == mode.id }
        if (idx >= 0) {
            list[idx] = mode
        } else {
            list.add(mode)
        }
        saveFocusModes(list)
    }

    fun deleteFocusMode(modeId: String) {
        val list = getFocusModes().filterNot { it.id == modeId && !it.isBuiltIn }
        saveFocusModes(list)
        if (activeFocusModeId == modeId) {
            activeFocusModeId = null
        }
    }

    fun lockFocusMode(modeId: String, durationMillis: Long) {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = getCurrentBootCount()
        val list = getFocusModes().map { mode ->
            if (mode.id == modeId) {
                mode.copy(
                    lockdownUntilMillis = nowWall + durationMillis,
                    lockdownDurationMillis = durationMillis,
                    lockdownStartElapsed = nowElapsed,
                    lockdownBootCount = bootCount
                )
            } else {
                mode
            }
        }
        saveFocusModes(list)
        activeFocusModeId = modeId
        isMasterEnabled = true
    }

    fun getModeLockdownRemainingMillis(mode: FocusMode): Long {
        if (mode.lockdownDurationMillis <= 0L || mode.lockdownStartElapsed < 0L) {
            return 0L
        }
        val currentBootCount = getCurrentBootCount()
        val nowElapsed = SystemClock.elapsedRealtime()
        val sameBoot = (mode.lockdownBootCount == -1 && nowElapsed >= mode.lockdownStartElapsed) ||
            (mode.lockdownBootCount != -1 && mode.lockdownBootCount == currentBootCount && nowElapsed >= mode.lockdownStartElapsed)

        if (sameBoot) {
            val elapsed = (nowElapsed - mode.lockdownStartElapsed).coerceAtLeast(0L)
            return (mode.lockdownDurationMillis - elapsed).coerceAtLeast(0L)
        }

        val wallRemaining = (mode.lockdownUntilMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        return wallRemaining.coerceAtMost(mode.lockdownDurationMillis)
    }

    fun isModeLockdownActive(mode: FocusMode): Boolean {
        return getModeLockdownRemainingMillis(mode) > 0L
    }

    fun isModeAutoLocked(mode: FocusMode, now: Calendar = Calendar.getInstance()): Boolean {
        return mode.scheduleEnabled && mode.scheduleRules.any { it.enabled } && mode.shouldEnforceNow(now)
    }

    fun hasAnyLockedFocusMode(): Boolean {
        return getFocusModes().any { isModeLockdownActive(it) || isModeAutoLocked(it) }
    }

    fun isProtectionLocked(): Boolean {
        return isLockdownActive() || hasAnyLockedFocusMode()
    }

    fun formatModeLockdownRemaining(mode: FocusMode): String {
        val remaining = getModeLockdownRemainingMillis(mode)
        val totalMinutes = ((remaining + 59_999L) / 60_000L).coerceAtLeast(1L)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
            hours > 0 -> "${hours}h"
            else -> "${minutes}m"
        }
    }

    // --- Website Blocker (Local DNS VPN) ---

    var isWebsiteBlockerEnabled: Boolean
        get() = prefs.getBoolean(KEY_WEBSITE_BLOCKER_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WEBSITE_BLOCKER_ENABLED, value).apply()
        }

    fun getBlockedDomains(): Set<String> {
        if (!prefs.contains(KEY_BLOCKED_DOMAINS)) {
            val defaults = DEFAULT_BLOCKED_DOMAINS
            prefs.edit().putStringSet(KEY_BLOCKED_DOMAINS, defaults).apply()
            return defaults
        }
        return prefs.getStringSet(KEY_BLOCKED_DOMAINS, emptySet())?.toSet() ?: emptySet()
    }

    fun addBlockedDomain(rawDomain: String): String? {
        val domain = normalizeDomain(rawDomain) ?: return null
        val updated = getBlockedDomains().toMutableSet()
        return if (updated.add(domain)) {
            prefs.edit().putStringSet(KEY_BLOCKED_DOMAINS, updated).apply()
            domain
        } else {
            null
        }
    }

    fun removeBlockedDomain(domain: String) {
        val updated = getBlockedDomains().toMutableSet()
        updated.remove(domain)
        prefs.edit().putStringSet(KEY_BLOCKED_DOMAINS, updated).apply()
    }

    fun restoreDefaultBlockedDomains() {
        val updated = getBlockedDomains().toMutableSet()
        updated.addAll(DEFAULT_BLOCKED_DOMAINS)
        prefs.edit().putStringSet(KEY_BLOCKED_DOMAINS, updated).apply()
    }

    companion object {
        const val PREFS_NAME = "appgate_prefs"
        const val KEY_MASTER_ENABLED = "master_enabled"
        const val KEY_BLOCK_MODE = "block_mode"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_BLOCKED_PACKAGES = "blocked_packages"
        const val KEY_PAUSED_PACKAGES = "paused_packages"
        const val KEY_APP_SCHEDULES = "app_schedules_json"

        const val KEY_FOCUS_MODES_JSON = "focus_modes_json"
        const val KEY_ACTIVE_FOCUS_MODE_ID = "active_focus_mode_id"

        const val KEY_WEBSITE_BLOCKER_ENABLED = "website_blocker_enabled"
        const val KEY_BLOCKED_DOMAINS = "blocked_domains"

        const val KEY_LOCKDOWN_TYPE = "lockdown_type"
        const val KEY_LOCKDOWN_PIN_HASH = "lockdown_pin_hash"
        const val KEY_LOCKDOWN_UNTIL = "lockdown_until"
        const val KEY_LOCKDOWN_DURATION = "lockdown_duration"
        const val KEY_LOCKDOWN_START_ELAPSED = "lockdown_start_elapsed"
        const val KEY_LOCKDOWN_BOOT_COUNT = "lockdown_boot_count"
        const val KEY_LOCKDOWN_BLOCK_SETTINGS = "lockdown_block_settings"

        const val ANDROID_SETTINGS_PACKAGE = "com.android.settings"

        const val MODE_ID_STUDY = "study"
        const val MODE_ID_BEDTIME = "bedtime"
        const val MODE_ID_SOCIAL_MEDIA = "social_media"

        val DEFAULT_SOCIAL_MEDIA_PACKAGES: Set<String> = setOf(
            "com.instagram.android",
            "com.facebook.katana",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.twitter.android",
            "com.reddit.frontpage",
            "com.snapchat.android",
            "com.pinterest",
            "com.instagram.barcelona",
            "com.google.android.youtube"
        )

        val SETTINGS_PACKAGES: Set<String> = setOf(
            "com.android.settings",
            "com.android.settings.intelligence",
            "com.vivo.settings",
            "com.vivo.permissionmanager",
            "com.iqoo.secure",
            "com.coloros.settings",
            "com.oplus.settings",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
        )

        // Never blocked by Whitelist Focus Modes (so phone calls, emergency & keyboards keep working)
        val ESSENTIAL_SAFE_PACKAGES: Set<String> = setOf(
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.incallui",
            "com.google.android.dialer",
            "com.android.dialer",
            "com.vivo.dialer",
            "com.android.emergency",
            "com.android.contacts",
            "com.google.android.contacts",
            "com.android.deskclock",
            "com.google.android.deskclock",
            "com.vivo.alarmclock",
            "com.google.android.inputmethod.latin",
            "com.vivo.keyboard",
            "com.touchtype.swiftkey",
            "com.samsung.android.honeyboard",
            "com.android.systemui"
        )

        val DEFAULT_BLOCKED_DOMAINS: Set<String> = setOf(
            "instagram.com",
            "facebook.com",
            "tiktok.com",
            "twitter.com",
            "x.com",
            "reddit.com",
            "youtube.com",
            "snapchat.com",
            "pinterest.com",
            "threads.net",
            "netflix.com",
            "twitch.tv"
        )

        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
        private val DOMAIN_REGEX = Regex("^([a-z0-9-]+\\.)+[a-z]{2,}$")

        fun defaultFocusModes(): List<FocusMode> {
            return listOf(
                FocusMode(
                    id = MODE_ID_STUDY,
                    name = "Study Mode",
                    type = FocusModeType.WHITELIST,
                    packages = emptySet(),
                    isBuiltIn = true,
                    blockWebsites = true,
                    scheduleEnabled = false,
                    scheduleRules = emptyList()
                ),
                FocusMode(
                    id = MODE_ID_BEDTIME,
                    name = "Bedtime Mode",
                    type = FocusModeType.WHITELIST,
                    packages = emptySet(),
                    isBuiltIn = true,
                    blockWebsites = true,
                    scheduleEnabled = false,
                    scheduleRules = emptyList()
                ),
                FocusMode(
                    id = MODE_ID_SOCIAL_MEDIA,
                    name = "Social Media Addiction",
                    type = FocusModeType.BLACKLIST,
                    packages = DEFAULT_SOCIAL_MEDIA_PACKAGES,
                    isBuiltIn = true,
                    blockWebsites = true,
                    scheduleEnabled = false,
                    scheduleRules = listOf(
                        TimeWindowRule(
                            type = ScheduleRuleType.ALLOW,
                            startMinutes = 12 * 60,
                            endMinutes = 13 * 60,
                            days = TimeWindowRule.ALL_DAYS,
                            enabled = true
                        ),
                        TimeWindowRule(
                            type = ScheduleRuleType.ALLOW,
                            startMinutes = 19 * 60,
                            endMinutes = 20 * 60,
                            days = TimeWindowRule.ALL_DAYS,
                            enabled = true
                        )
                    )
                )
            )
        }

        fun normalizeDomain(raw: String): String? {
            var d = raw.trim().lowercase(Locale.ROOT)
            d = d.removePrefix("https://").removePrefix("http://")
            d = d.substringBefore("/").substringBefore("?").substringBefore("#").substringBefore(":")
            d = d.removePrefix("www.").removePrefix("*.")
            d = d.trim('.')
            return if (DOMAIN_REGEX.matches(d)) d else null
        }

        fun isDomainBlocked(queryDomain: String, blockedDomains: Set<String>): Boolean {
            val clean = queryDomain.trim().trimEnd('.').lowercase(Locale.ROOT)
            if (clean.isEmpty()) return false
            return blockedDomains.any { blocked ->
                clean == blocked || clean.endsWith(".$blocked")
            }
        }

        fun isValidPackageName(name: String): Boolean {
            return PACKAGE_REGEX.matches(name.trim())
        }

        /**
         * Evaluates whether a package should be blocked right now based on its time rules.
         * - No enabled rules -> always blocked.
         * - Only BLOCK rules -> blocked if any matches now, otherwise allowed.
         * - Only ALLOW rules -> allowed if any matches now, otherwise blocked.
         * - Both ALLOW and BLOCK rules -> BLOCK rules take precedence; if none matches,
         *   ALLOW rules grant access; outside both is blocked.
         */
        fun shouldBlockByRules(
            rules: List<TimeWindowRule>,
            now: Calendar = Calendar.getInstance()
        ): Boolean {
            val activeRules = rules.filter { it.enabled }
            if (activeRules.isEmpty()) return true

            val blockRules = activeRules.filter { it.type == ScheduleRuleType.BLOCK }
            val allowRules = activeRules.filter { it.type == ScheduleRuleType.ALLOW }

            if (blockRules.any { it.matches(now) }) {
                return true
            }
            if (allowRules.isNotEmpty()) {
                return allowRules.none { it.matches(now) }
            }
            return false
        }

        fun hashPin(pin: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest("appgate_salt:$pin".toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun getDefaultLauncherPackage(context: Context): String? {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val pm = context.packageManager
            val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            return resolveInfo?.activityInfo?.packageName
        }

        fun openHomeLauncher(context: Context) {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            }
            context.startActivity(homeIntent)
        }
    }
}

package com.appgate.blocker

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build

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
        prefs.edit()
            .putStringSet(KEY_BLOCKED_PACKAGES, updatedBlocked)
            .putStringSet(KEY_PAUSED_PACKAGES, updatedPaused)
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

    companion object {
        const val PREFS_NAME = "appgate_prefs"
        const val KEY_MASTER_ENABLED = "master_enabled"
        const val KEY_BLOCK_MODE = "block_mode"
        const val KEY_BLOCKED_PACKAGES = "blocked_packages"
        const val KEY_PAUSED_PACKAGES = "paused_packages"

        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

        fun isValidPackageName(name: String): Boolean {
            return PACKAGE_REGEX.matches(name.trim())
        }

        fun getDefaultLauncherPackage(context: Context): String? {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val pm = context.packageManager
            val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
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

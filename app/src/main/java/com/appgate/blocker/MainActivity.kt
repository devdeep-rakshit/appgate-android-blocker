package com.appgate.blocker

import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.appgate.blocker.databinding.ActivityMainBinding
import com.appgate.blocker.databinding.DialogEnableLockdownBinding
import com.appgate.blocker.databinding.ItemBlockedAppBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Calendar

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: BlockedAppsAdapter
    private var suppressChipListener = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = BlockedAppsStore(this)

        setupRecyclerView()
        setupControls()
    }

    override fun onResume() {
        super.onResume()
        if (store.isMasterEnabled) {
            KeepAliveService.start(this)
        } else {
            KeepAliveService.stop(this)
        }
        updateServiceStatus()
        updateModesAndWebUI()
        updateLockdownUI()
        refreshBlockedList()
    }

    private fun setupRecyclerView() {
        adapter = BlockedAppsAdapter(
            onSchedule = { pkg ->
                val intent = Intent(this, AppScheduleActivity::class.java).apply {
                    putExtra(AppScheduleActivity.EXTRA_PACKAGE_NAME, pkg)
                }
                startActivity(intent)
            },
            onToggleRule = { pkg, enabled ->
                if (store.isLockdownActive()) {
                    Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                    refreshBlockedList()
                    return@BlockedAppsAdapter
                }
                store.setPackageRuleEnabled(pkg, enabled)
                refreshBlockedList()
            },
            onDelete = { pkg ->
                if (store.isLockdownActive()) {
                    Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                    return@BlockedAppsAdapter
                }
                store.removePackage(pkg)
                refreshBlockedList()
                Toast.makeText(this, getString(R.string.removed_package, pkg), Toast.LENGTH_SHORT).show()
            }
        )
        binding.rvBlockedApps.layoutManager = LinearLayoutManager(this)
        binding.rvBlockedApps.adapter = adapter
    }

    private fun setupControls() {
        binding.btnToggleTheme.setOnClickListener {
            showThemePickerDialog()
        }

        binding.switchMasterEnabled.isChecked = store.isMasterEnabled
        binding.switchMasterEnabled.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!isChecked && store.isProtectionLocked()) {
                buttonView.isChecked = true
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            store.isMasterEnabled = isChecked
            if (isChecked) KeepAliveService.start(this) else KeepAliveService.stop(this)
        }

        binding.btnAccessibilitySettings.setOnClickListener {
            if (store.isLockdownActive() && store.lockdownBlockSettings) {
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnKeepAlive.setOnClickListener {
            showKeepAliveDialog()
        }

        binding.btnManageModes.setOnClickListener {
            startActivity(Intent(this, ModesActivity::class.java))
        }

        binding.btnWebBlocker.setOnClickListener {
            startActivity(Intent(this, WebsiteBlockerActivity::class.java))
        }

        binding.btnLockdownAction.setOnClickListener {
            when (store.lockdownType) {
                LockdownType.NONE -> showEnableLockdownDialog()
                LockdownType.PIN -> showUnlockPinDialog()
                LockdownType.TIMER -> {
                    Toast.makeText(
                        this,
                        getString(R.string.lockdown_on_timer_sub, store.formatRemainingLockdown()),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        binding.switchPreventUninstall.setOnClickListener {
            toggleDeviceAdmin()
        }

        binding.switchHideIcon.setOnClickListener {
            toggleLauncherIcon()
        }

        // Restore selected block mode
        applyBlockModeSelection(store.blockMode)

        binding.chipGroupBlockMode.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressChipListener) return@setOnCheckedStateChangeListener
            if (store.isLockdownActive()) {
                applyBlockModeSelection(store.blockMode)
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                return@setOnCheckedStateChangeListener
            }
            val mode = when (checkedIds.firstOrNull()) {
                R.id.chipModeScreen -> BlockMode.BLOCK_SCREEN
                R.id.chipModeBack -> BlockMode.BACK_ACTION
                else -> BlockMode.HOME_LAUNCHER
            }
            store.blockMode = mode
            updateModeHint(mode)
        }

        binding.btnAddPackage.setOnClickListener {
            addManualPackage()
        }

        binding.etPackageName.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addManualPackage()
                true
            } else {
                false
            }
        }

        binding.btnBrowseApps.setOnClickListener {
            startActivity(Intent(this, InstalledAppsActivity::class.java))
        }
    }

    private fun applyBlockModeSelection(mode: BlockMode) {
        suppressChipListener = true
        when (mode) {
            BlockMode.HOME_LAUNCHER -> binding.chipModeHome.isChecked = true
            BlockMode.BLOCK_SCREEN -> binding.chipModeScreen.isChecked = true
            BlockMode.BACK_ACTION -> binding.chipModeBack.isChecked = true
        }
        suppressChipListener = false
        updateModeHint(mode)
    }

    private fun updateModeHint(mode: BlockMode) {
        val hintRes = when (mode) {
            BlockMode.HOME_LAUNCHER -> R.string.mode_home_hint
            BlockMode.BLOCK_SCREEN -> R.string.mode_screen_hint
            BlockMode.BACK_ACTION -> R.string.mode_back_hint
        }
        binding.tvModeHint.setText(hintRes)
    }

    private fun showThemePickerDialog() {
        val labels = arrayOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        val modes = arrayOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK)
        val currentIndex = modes.indexOf(store.themeMode).coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.theme_mode_title)
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                val selected = modes[which]
                store.themeMode = selected
                AppCompatDelegate.setDefaultNightMode(selected.nightMode)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.schedule_cancel, null)
            .show()
    }

    private fun showKeepAliveDialog() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val alreadyIgnoring = pm.isIgnoringBatteryOptimizations(packageName)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.keep_alive_title)
            .setMessage(R.string.keep_alive_message)
            .setPositiveButton(R.string.keep_alive_battery_btn) { _, _ ->
                if (!alreadyIgnoring) {
                    try {
                        val intent = Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                } else {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
            .setNeutralButton(R.string.keep_alive_app_info_btn) { _, _ ->
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
            .setNegativeButton(R.string.schedule_cancel, null)
            .show()
    }

    private fun getLauncherAliasComponent(): ComponentName {
        return ComponentName(this, "$packageName.LauncherAlias")
    }

    private fun isLauncherIconHidden(): Boolean {
        val state = packageManager.getComponentEnabledSetting(getLauncherAliasComponent())
        return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    private fun setLauncherIconHidden(hidden: Boolean) {
        val newState = if (hidden) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        packageManager.setComponentEnabledSetting(
            getLauncherAliasComponent(),
            newState,
            PackageManager.DONT_KILL_APP
        )
        Toast.makeText(
            this,
            if (hidden) R.string.hide_icon_hidden_toast else R.string.hide_icon_shown_toast,
            Toast.LENGTH_SHORT
        ).show()
        updateProtectionUI()
    }

    private fun toggleDeviceAdmin() {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComponent = AppGateDeviceAdminReceiver.getComponentName(this)
        val isActive = dpm.isAdminActive(adminComponent)

        if (isActive && store.isLockdownActive()) {
            Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
            updateProtectionUI()
            return
        }

        if (!isActive) {
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    getString(R.string.admin_prompt_explanation)
                )
            }
            startActivity(intent)
        } else {
            dpm.removeActiveAdmin(adminComponent)
            updateProtectionUI()
        }
    }

    private fun toggleLauncherIcon() {
        if (store.isLockdownActive()) {
            Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
            updateProtectionUI()
            return
        }

        val currentlyHidden = isLauncherIconHidden()
        if (!currentlyHidden) {
            // Confirm before hiding so the user knows how to reopen AppGate
            updateProtectionUI()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.hide_icon_confirm_title)
                .setMessage(R.string.hide_icon_confirm_msg)
                .setNegativeButton(R.string.schedule_cancel, null)
                .setPositiveButton(R.string.hide_icon_confirm_btn) { _, _ ->
                    setLauncherIconHidden(true)
                }
                .show()
        } else {
            setLauncherIconHidden(false)
        }
    }

    private fun updateModesAndWebUI() {
        val activeMode = store.getActiveFocusMode()
        val webOn = store.isWebsiteBlockerEnabled
        val modePart = if (activeMode != null) {
            val typeLabel = if (activeMode.type == FocusModeType.WHITELIST) "Allowed Only" else "Block List"
            "Active: ${activeMode.name} ($typeLabel)"
        } else {
            getString(R.string.modes_none_active)
        }
        val webPart = if (webOn) "Web Blocker: ON (${store.getBlockedDomains().size} sites)" else "Web Blocker: OFF"
        binding.tvModesStatus.text = "$modePart  •  $webPart"
    }

    private fun updateProtectionUI() {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminActive = dpm.isAdminActive(AppGateDeviceAdminReceiver.getComponentName(this))
        val iconHidden = isLauncherIconHidden()
        val locked = store.isLockdownActive()

        binding.switchPreventUninstall.isChecked = adminActive
        binding.tvAdminSubtitle.setText(if (adminActive) R.string.admin_on_sub else R.string.admin_off_sub)
        binding.switchPreventUninstall.isEnabled = !(locked && adminActive)

        binding.switchHideIcon.isChecked = iconHidden
        binding.tvHideIconSubtitle.setText(if (iconHidden) R.string.hide_icon_on_sub else R.string.hide_icon_off_sub)
        binding.switchHideIcon.isEnabled = !locked
    }

    private fun showEnableLockdownDialog() {
        val dialogBinding = DialogEnableLockdownBinding.inflate(layoutInflater)

        dialogBinding.chipGroupLockType.setOnCheckedStateChangeListener { _, checkedIds ->
            val isTimer = checkedIds.firstOrNull() == R.id.chipLockTimer
            dialogBinding.layoutPinInputs.visibility = if (isTimer) View.GONE else View.VISIBLE
            dialogBinding.layoutTimerOptions.visibility = if (isTimer) View.VISIBLE else View.GONE
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.lockdown_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.schedule_cancel, null)
            .setPositiveButton(R.string.lockdown_enable, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val blockSettings = dialogBinding.cbBlockSettings.isChecked
                if (dialogBinding.chipLockTimer.isChecked) {
                    val durationMs = when (dialogBinding.chipGroupDuration.checkedChipId) {
                        R.id.chipDur30m -> 30L * 60_000L
                        R.id.chipDur3h -> 3L * 3_600_000L
                        R.id.chipDur8h -> 8L * 3_600_000L
                        R.id.chipDur24h -> 24L * 3_600_000L
                        else -> 60L * 60_000L
                    }
                    store.enableTimerLockdown(durationMs, blockSettings)
                } else {
                    val pin = dialogBinding.etPin.text?.toString()?.trim().orEmpty()
                    val confirm = dialogBinding.etPinConfirm.text?.toString()?.trim().orEmpty()
                    if (pin.length !in 4..8 || !pin.all { it.isDigit() }) {
                        Toast.makeText(this, R.string.lockdown_pin_invalid, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (pin != confirm) {
                        Toast.makeText(this, R.string.lockdown_pin_mismatch, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    store.enablePinLockdown(pin, blockSettings)
                }

                Toast.makeText(this, R.string.lockdown_enabled_toast, Toast.LENGTH_SHORT).show()
                updateLockdownUI()
                refreshBlockedList()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun showUnlockPinDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.lockdown_pin_hint)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            maxEms = 8
        }
        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.lockdown_unlock)
            .setView(container)
            .setNegativeButton(R.string.schedule_cancel, null)
            .setPositiveButton(R.string.lockdown_unlock, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val entered = input.text?.toString()?.trim().orEmpty()
                if (store.unlockWithPin(entered)) {
                    Toast.makeText(this, R.string.lockdown_disabled_toast, Toast.LENGTH_SHORT).show()
                    updateLockdownUI()
                    refreshBlockedList()
                    dialog.dismiss()
                } else {
                    Toast.makeText(this, R.string.lockdown_pin_wrong, Toast.LENGTH_SHORT).show()
                }
            }
        }

        dialog.show()
    }

    private fun updateLockdownUI() {
        val type = store.lockdownType
        val locked = type != LockdownType.NONE
        val protectionLocked = store.isProtectionLocked()

        binding.switchMasterEnabled.isChecked = store.isMasterEnabled
        binding.switchMasterEnabled.isEnabled = !protectionLocked
        binding.etPackageName.isEnabled = !locked
        binding.btnAddPackage.isEnabled = !locked
        binding.chipModeHome.isEnabled = !locked
        binding.chipModeScreen.isEnabled = !locked
        binding.chipModeBack.isEnabled = !locked

        when (type) {
            LockdownType.NONE -> {
                binding.cardLockdown.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.surface_card)
                )
                binding.ivLockdownIcon.setImageResource(R.drawable.ic_lock_open)
                binding.tvLockdownTitle.setText(R.string.lockdown_title)
                binding.tvLockdownTitle.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                binding.tvLockdownSubtitle.setText(R.string.lockdown_off_sub)
                binding.btnLockdownAction.setText(R.string.lockdown_enable)
                binding.btnLockdownAction.isEnabled = true
            }
            LockdownType.PIN -> {
                binding.cardLockdown.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.status_lock_bg)
                )
                binding.ivLockdownIcon.setImageResource(R.drawable.ic_lock)
                binding.tvLockdownTitle.setText(R.string.lockdown_on_title)
                binding.tvLockdownTitle.setTextColor(ContextCompat.getColor(this, R.color.status_lock))
                binding.tvLockdownSubtitle.setText(R.string.lockdown_on_pin_sub)
                binding.btnLockdownAction.setText(R.string.lockdown_unlock)
                binding.btnLockdownAction.isEnabled = true
            }
            LockdownType.TIMER -> {
                binding.cardLockdown.setCardBackgroundColor(
                    ContextCompat.getColor(this, R.color.status_lock_bg)
                )
                binding.ivLockdownIcon.setImageResource(R.drawable.ic_lock)
                binding.tvLockdownTitle.setText(R.string.lockdown_on_title)
                binding.tvLockdownTitle.setTextColor(ContextCompat.getColor(this, R.color.status_lock))
                binding.tvLockdownSubtitle.text =
                    getString(R.string.lockdown_on_timer_sub, store.formatRemainingLockdown())
                binding.btnLockdownAction.text = store.formatRemainingLockdown()
                binding.btnLockdownAction.isEnabled = true
            }
        }
        updateProtectionUI()
    }

    private fun addManualPackage() {
        if (store.isLockdownActive()) {
            Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
            return
        }
        val pkg = binding.etPackageName.text?.toString()?.trim().orEmpty()
        if (!BlockedAppsStore.isValidPackageName(pkg)) {
            Toast.makeText(this, R.string.error_invalid_package, Toast.LENGTH_SHORT).show()
            return
        }
        if (pkg == packageName) {
            Toast.makeText(this, R.string.error_self_package, Toast.LENGTH_SHORT).show()
            return
        }
        val launcher = BlockedAppsStore.getDefaultLauncherPackage(this)
        if (launcher != null && pkg == launcher) {
            Toast.makeText(this, R.string.error_launcher_package, Toast.LENGTH_SHORT).show()
            return
        }

        val added = store.addPackage(pkg)
        if (added) {
            binding.etPackageName.text?.clear()
            refreshBlockedList()
            Toast.makeText(this, getString(R.string.added_package, pkg), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, getString(R.string.already_blocked, pkg), Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateServiceStatus() {
        val active = AppBlockerService.isServiceEnabled(this)
        if (active) {
            binding.cardServiceStatus.setCardBackgroundColor(
                ContextCompat.getColor(this, R.color.status_active_bg)
            )
            binding.tvServiceTitle.setText(R.string.status_active)
            binding.tvServiceTitle.setTextColor(
                ContextCompat.getColor(this, R.color.status_active)
            )
            binding.tvServiceSubtitle.setText(R.string.status_active_sub)
            binding.btnAccessibilitySettings.setText(R.string.manage_service)
        } else {
            binding.cardServiceStatus.setCardBackgroundColor(
                ContextCompat.getColor(this, R.color.status_inactive_bg)
            )
            binding.tvServiceTitle.setText(R.string.status_inactive)
            binding.tvServiceTitle.setTextColor(
                ContextCompat.getColor(this, R.color.status_inactive)
            )
            binding.tvServiceSubtitle.setText(R.string.status_inactive_sub)
            binding.btnAccessibilitySettings.setText(R.string.enable_service)
        }
    }

    private fun refreshBlockedList() {
        val pm = packageManager
        val locked = store.isLockdownActive()
        val now = Calendar.getInstance()
        val schedules = store.getAllSchedules()

        val items = store.getBlockedPackages()
            .sorted()
            .map { pkg ->
                val appInfo = try {
                    pm.getApplicationInfo(pkg, 0)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
                val label = appInfo?.let { pm.getApplicationLabel(it).toString() }
                    ?: getString(R.string.not_installed)
                val icon = appInfo?.let { pm.getApplicationIcon(it) }
                val ruleEnabled = store.isPackageRuleEnabled(pkg)
                val rules = schedules[pkg].orEmpty()
                val activeRules = rules.filter { it.enabled }

                val (summary, isBlockedNow) = when {
                    !ruleEnabled -> getString(R.string.schedule_paused) to false
                    activeRules.isEmpty() -> getString(R.string.schedule_always_blocked) to true
                    else -> {
                        val blockedNow = BlockedAppsStore.shouldBlockByRules(rules, now)
                        val statusText = if (blockedNow) {
                            getString(R.string.schedule_status_blocked_now)
                        } else {
                            getString(R.string.schedule_status_allowed_now)
                        }
                        "${getString(R.string.schedule_rules_count, activeRules.size)} • $statusText" to blockedNow
                    }
                }

                BlockedAppItem(
                    packageName = pkg,
                    appLabel = label,
                    icon = icon,
                    isEnabled = ruleEnabled,
                    scheduleSummary = summary,
                    isBlockedNow = isBlockedNow
                )
            }

        adapter.submitList(items, locked)
        binding.tvBlockedTitle.text = getString(R.string.blocked_list_title, items.size)
        binding.tvEmptyState.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.rvBlockedApps.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    data class BlockedAppItem(
        val packageName: String,
        val appLabel: String,
        val icon: Drawable?,
        val isEnabled: Boolean,
        val scheduleSummary: String,
        val isBlockedNow: Boolean
    )

    private class BlockedAppsAdapter(
        private val onSchedule: (String) -> Unit,
        private val onToggleRule: (String, Boolean) -> Unit,
        private val onDelete: (String) -> Unit
    ) : RecyclerView.Adapter<BlockedAppsAdapter.ViewHolder>() {

        private var items: List<BlockedAppItem> = emptyList()
        private var locked: Boolean = false

        fun submitList(newItems: List<BlockedAppItem>, isLocked: Boolean) {
            items = newItems
            locked = isLocked
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemBlockedAppBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val ctx = holder.itemView.context
            with(holder.binding) {
                tvAppName.text = item.appLabel
                tvPackageName.text = item.packageName
                tvScheduleSummary.text = item.scheduleSummary
                val colorRes = when {
                    !item.isEnabled -> R.color.text_secondary
                    item.isBlockedNow -> R.color.badge_block_text
                    else -> R.color.badge_allow_text
                }
                tvScheduleSummary.setTextColor(ContextCompat.getColor(ctx, colorRes))

                if (item.icon != null) {
                    ivAppIcon.setImageDrawable(item.icon)
                } else {
                    ivAppIcon.setImageResource(R.drawable.ic_app_placeholder)
                }

                btnSchedule.setOnClickListener {
                    onSchedule(item.packageName)
                }

                switchRuleEnabled.setOnCheckedChangeListener(null)
                switchRuleEnabled.isChecked = item.isEnabled
                switchRuleEnabled.isEnabled = !locked
                switchRuleEnabled.setOnCheckedChangeListener { _, isChecked ->
                    onToggleRule(item.packageName, isChecked)
                }

                btnDelete.isEnabled = !locked
                btnDelete.alpha = if (locked) 0.35f else 1f
                btnDelete.setOnClickListener {
                    onDelete(item.packageName)
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(val binding: ItemBlockedAppBinding) :
            RecyclerView.ViewHolder(binding.root)
    }
}

package com.appgate.blocker

import android.app.TimePickerDialog
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.appgate.blocker.databinding.ActivityModeEditorBinding
import com.appgate.blocker.databinding.DialogAddScheduleRuleBinding
import com.appgate.blocker.databinding.ItemInstalledAppBinding
import com.appgate.blocker.databinding.ItemScheduleRuleBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.UUID

class ModeEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityModeEditorBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: SelectAppsAdapter

    private var existingMode: FocusMode? = null
    private var selectedPackages: MutableSet<String> = mutableSetOf()
    private var scheduleRules: MutableList<TimeWindowRule> = mutableListOf()
    private var allApps: List<AppEntry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModeEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = BlockedAppsStore(this)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val modeId = intent.getStringExtra(EXTRA_MODE_ID)
        existingMode = store.getFocusModeById(modeId)

        val isStudyMode = existingMode?.id == BlockedAppsStore.MODE_ID_STUDY

        existingMode?.let { mode ->
            binding.etModeName.setText(mode.name)
            if (mode.type == FocusModeType.BLACKLIST) {
                binding.chipBlacklist.isChecked = true
            } else {
                binding.chipWhitelist.isChecked = true
            }
            binding.switchBlockWebsites.isChecked = mode.blockWebsites
            binding.switchScheduleEnabled.isChecked = mode.scheduleEnabled
            scheduleRules = mode.scheduleRules.toMutableList()
            selectedPackages = mode.packages.toMutableSet()
            binding.btnDeleteMode.visibility = if (mode.isBuiltIn) View.GONE else View.VISIBLE
        } ?: run {
            binding.toolbar.title = "New Custom Mode"
            binding.chipBlacklist.isChecked = true
            binding.switchBlockWebsites.isChecked = false
            binding.switchScheduleEnabled.isChecked = false
            binding.btnDeleteMode.visibility = View.GONE
        }

        // Study Mode uses Whitelist/Blacklist only; Bedtime, Social Media & Custom modes use Schedule only
        if (isStudyMode) {
            binding.chipGroupModeType.visibility = View.VISIBLE
            binding.tvModeTypeHint.visibility = View.VISIBLE
            binding.layoutScheduleSection.visibility = View.GONE
        } else {
            binding.chipGroupModeType.visibility = View.GONE
            binding.tvModeTypeHint.visibility = View.GONE
            binding.layoutScheduleSection.visibility = View.VISIBLE
        }

        renderScheduleRules()
        binding.btnAddModeRule.setOnClickListener {
            showAddRuleDialog()
        }

        adapter = SelectAppsAdapter { pkg, selected ->
            if (selected) selectedPackages.add(pkg) else selectedPackages.remove(pkg)
        }
        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter

        binding.btnAddCustomPackage.setOnClickListener {
            addCustomPackage()
        }

        binding.etCustomPackage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                addCustomPackage()
                true
            } else {
                false
            }
        }

        binding.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                applyFilter()
            }
        })

        binding.btnSaveMode.setOnClickListener {
            saveMode()
        }

        binding.btnDeleteMode.setOnClickListener {
            existingMode?.let { mode ->
                if (!mode.isBuiltIn) {
                    store.deleteFocusMode(mode.id)
                    finish()
                }
            }
        }

        loadApps()
    }

    private fun renderScheduleRules() {
        val container = binding.layoutScheduleRules
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)
        scheduleRules.sortedWith(compareBy({ it.startMinutes }, { it.endMinutes })).forEach { rule ->
            val itemBinding = ItemScheduleRuleBinding.inflate(inflater, container, false)
            if (rule.type == ScheduleRuleType.ALLOW) {
                itemBinding.tvRuleBadge.setText(R.string.schedule_rule_allow)
                itemBinding.tvRuleBadge.setTextColor(ContextCompat.getColor(this, R.color.badge_allow_text))
                itemBinding.tvRuleBadge.setBackgroundColor(ContextCompat.getColor(this, R.color.badge_allow_bg))
            } else {
                itemBinding.tvRuleBadge.setText(R.string.schedule_rule_block)
                itemBinding.tvRuleBadge.setTextColor(ContextCompat.getColor(this, R.color.badge_block_text))
                itemBinding.tvRuleBadge.setBackgroundColor(ContextCompat.getColor(this, R.color.badge_block_bg))
            }
            itemBinding.tvTimeRange.text = rule.formatTimeRange()
            itemBinding.tvDaysSummary.text = rule.formatDaysSummary()
            itemBinding.switchRuleEnabled.isChecked = rule.enabled
            itemBinding.switchRuleEnabled.setOnCheckedChangeListener { _, isChecked ->
                val idx = scheduleRules.indexOfFirst { it.id == rule.id }
                if (idx >= 0) {
                    scheduleRules[idx] = scheduleRules[idx].copy(enabled = isChecked)
                }
            }
            itemBinding.btnDeleteRule.setOnClickListener {
                scheduleRules.removeAll { it.id == rule.id }
                renderScheduleRules()
            }
            container.addView(itemBinding.root)
        }
    }

    private fun showAddRuleDialog() {
        val dialogBinding = DialogAddScheduleRuleBinding.inflate(layoutInflater)
        var startMinutes = 12 * 60
        var endMinutes = 13 * 60

        fun updateTimeButtons() {
            dialogBinding.btnStartTime.text =
                "${getString(R.string.schedule_start_time)}: ${TimeWindowRule.formatMinutes(startMinutes)}"
            dialogBinding.btnEndTime.text =
                "${getString(R.string.schedule_end_time)}: ${TimeWindowRule.formatMinutes(endMinutes)}"
        }
        updateTimeButtons()

        dialogBinding.btnStartTime.setOnClickListener {
            TimePickerDialog(
                this,
                { _, hour, minute ->
                    startMinutes = hour * 60 + minute
                    updateTimeButtons()
                },
                startMinutes / 60,
                startMinutes % 60,
                true
            ).show()
        }

        dialogBinding.btnEndTime.setOnClickListener {
            TimePickerDialog(
                this,
                { _, hour, minute ->
                    endMinutes = hour * 60 + minute
                    updateTimeButtons()
                },
                endMinutes / 60,
                endMinutes % 60,
                true
            ).show()
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.schedule_add_rule)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.schedule_cancel, null)
            .setPositiveButton(R.string.schedule_save, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val days = mutableSetOf<Int>()
                if (dialogBinding.chipMon.isChecked) days.add(Calendar.MONDAY)
                if (dialogBinding.chipTue.isChecked) days.add(Calendar.TUESDAY)
                if (dialogBinding.chipWed.isChecked) days.add(Calendar.WEDNESDAY)
                if (dialogBinding.chipThu.isChecked) days.add(Calendar.THURSDAY)
                if (dialogBinding.chipFri.isChecked) days.add(Calendar.FRIDAY)
                if (dialogBinding.chipSat.isChecked) days.add(Calendar.SATURDAY)
                if (dialogBinding.chipSun.isChecked) days.add(Calendar.SUNDAY)

                if (days.isEmpty()) {
                    Toast.makeText(this, R.string.schedule_select_day, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val type = if (dialogBinding.chipRuleAllow.isChecked) {
                    ScheduleRuleType.ALLOW
                } else {
                    ScheduleRuleType.BLOCK
                }

                scheduleRules.add(
                    TimeWindowRule(
                        type = type,
                        startMinutes = startMinutes,
                        endMinutes = endMinutes,
                        days = days,
                        enabled = true
                    )
                )
                binding.switchScheduleEnabled.isChecked = true
                renderScheduleRules()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun saveMode() {
        val name = binding.etModeName.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            Toast.makeText(this, R.string.mode_name_required, Toast.LENGTH_SHORT).show()
            return
        }
        val isStudyMode = existingMode?.id == BlockedAppsStore.MODE_ID_STUDY
        val type = if (isStudyMode) {
            if (binding.chipBlacklist.isChecked) FocusModeType.BLACKLIST else FocusModeType.WHITELIST
        } else {
            FocusModeType.BLACKLIST
        }
        val updated = FocusMode(
            id = existingMode?.id ?: UUID.randomUUID().toString(),
            name = name,
            type = type,
            packages = selectedPackages.toSet(),
            isBuiltIn = existingMode?.isBuiltIn ?: false,
            blockWebsites = binding.switchBlockWebsites.isChecked,
            scheduleEnabled = if (isStudyMode) false else binding.switchScheduleEnabled.isChecked,
            scheduleRules = if (isStudyMode) emptyList() else scheduleRules.toList()
        )
        store.upsertFocusMode(updated)
        Toast.makeText(this, R.string.mode_saved_toast, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun addCustomPackage() {
        val pkg = binding.etCustomPackage.text?.toString()?.trim().orEmpty()
        if (!BlockedAppsStore.isValidPackageName(pkg)) {
            Toast.makeText(this, R.string.error_invalid_package, Toast.LENGTH_SHORT).show()
            return
        }
        if (pkg == packageName) {
            Toast.makeText(this, R.string.error_self_package, Toast.LENGTH_SHORT).show()
            return
        }
        selectedPackages.add(pkg)

        if (allApps.none { it.packageName == pkg }) {
            val pm = packageManager
            val appInfo = try {
                pm.getApplicationInfo(pkg, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            val label = appInfo?.let { pm.getApplicationLabel(it).toString() }
                ?: getString(R.string.not_installed)
            val icon = appInfo?.let { pm.getApplicationIcon(it) }
                ?: ContextCompat.getDrawable(this, R.drawable.ic_app_placeholder)!!
            allApps = listOf(AppEntry(pkg, label, icon)) + allApps
        }

        binding.etCustomPackage.text?.clear()
        applyFilter()
        Toast.makeText(this, getString(R.string.added_package, pkg), Toast.LENGTH_SHORT).show()
    }

    private fun loadApps() {
        binding.progressLoading.visibility = View.VISIBLE
        binding.rvApps.visibility = View.GONE

        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pm = packageManager
                val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstalledApplications(0)
                }

                val entries = packages
                    .filter { it.packageName != packageName }
                    .filter { info ->
                        val isLaunchable = pm.getLaunchIntentForPackage(info.packageName) != null
                        val isSystemOnly = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                        isLaunchable || !isSystemOnly || info.packageName in selectedPackages
                    }
                    .map { info ->
                        AppEntry(
                            packageName = info.packageName,
                            label = pm.getApplicationLabel(info).toString(),
                            icon = pm.getApplicationIcon(info)
                        )
                    }
                    .toMutableList()

                // Keep custom/uninstalled packages visible if already saved in this mode
                val existingPkgs = entries.map { it.packageName }.toSet()
                val fallbackIcon = ContextCompat.getDrawable(this@ModeEditorActivity, R.drawable.ic_app_placeholder)!!
                selectedPackages.filter { it !in existingPkgs }.forEach { pkg ->
                    entries.add(AppEntry(pkg, getString(R.string.not_installed), fallbackIcon))
                }

                entries.sortedWith(
                    compareByDescending<AppEntry> { it.packageName in selectedPackages }
                        .thenBy { it.label.lowercase() }
                )
            }

            allApps = loaded
            binding.progressLoading.visibility = View.GONE
            binding.rvApps.visibility = View.VISIBLE
            applyFilter()
        }
    }

    private fun applyFilter() {
        val query = binding.etSearchApps.text?.toString()?.trim()?.lowercase().orEmpty()
        val filtered = if (query.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
            }
        }
        adapter.submitList(filtered, selectedPackages)
    }

    data class AppEntry(
        val packageName: String,
        val label: String,
        val icon: Drawable
    )

    private class SelectAppsAdapter(
        private val onToggle: (String, Boolean) -> Unit
    ) : RecyclerView.Adapter<SelectAppsAdapter.ViewHolder>() {

        private var items: List<AppEntry> = emptyList()
        private var selected: Set<String> = emptySet()

        fun submitList(newItems: List<AppEntry>, selectedSet: Set<String>) {
            items = newItems
            selected = selectedSet.toSet()
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemInstalledAppBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val entry = items[position]
            with(holder.binding) {
                ivAppIcon.setImageDrawable(entry.icon)
                tvAppName.text = entry.label
                tvPackageName.text = entry.packageName

                switchBlocked.setOnCheckedChangeListener(null)
                switchBlocked.isChecked = entry.packageName in selected
                switchBlocked.setOnCheckedChangeListener { _, isChecked ->
                    onToggle(entry.packageName, isChecked)
                    selected = if (isChecked) {
                        selected + entry.packageName
                    } else {
                        selected - entry.packageName
                    }
                }

                root.setOnClickListener {
                    switchBlocked.isChecked = !switchBlocked.isChecked
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(val binding: ItemInstalledAppBinding) :
            RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        const val EXTRA_MODE_ID = "extra_mode_id"
    }
}

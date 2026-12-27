package com.appgate.blocker

import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.appgate.blocker.databinding.ActivityAppScheduleBinding
import com.appgate.blocker.databinding.DialogAddScheduleRuleBinding
import com.appgate.blocker.databinding.ItemScheduleRuleBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Calendar

class AppScheduleActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppScheduleBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: ScheduleRulesAdapter
    private lateinit var targetPackage: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppScheduleBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = BlockedAppsStore(this)
        targetPackage = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        if (targetPackage.isEmpty()) {
            finish()
            return
        }

        binding.toolbar.setNavigationOnClickListener { finish() }

        bindAppHeader()
        setupRecyclerView()

        binding.btnAddRule.setOnClickListener {
            if (ensureNotLocked()) {
                showAddRuleDialog()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshRules()
    }

    private fun ensureNotLocked(): Boolean {
        if (store.isLockdownActive()) {
            Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun bindAppHeader() {
        val pm = packageManager
        val appInfo = try {
            pm.getApplicationInfo(targetPackage, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        binding.tvAppName.text = appInfo?.let { pm.getApplicationLabel(it).toString() }
            ?: getString(R.string.not_installed)
        binding.tvPackageName.text = targetPackage
        if (appInfo != null) {
            binding.ivAppIcon.setImageDrawable(pm.getApplicationIcon(appInfo))
        } else {
            binding.ivAppIcon.setImageResource(R.drawable.ic_app_placeholder)
        }
    }

    private fun setupRecyclerView() {
        adapter = ScheduleRulesAdapter(
            onToggle = { rule, enabled ->
                if (!ensureNotLocked()) {
                    refreshRules()
                    return@ScheduleRulesAdapter
                }
                store.setRuleEnabled(targetPackage, rule.id, enabled)
                refreshRules()
            },
            onDelete = { rule ->
                if (!ensureNotLocked()) return@ScheduleRulesAdapter
                store.removeRule(targetPackage, rule.id)
                refreshRules()
            }
        )
        binding.rvRules.layoutManager = LinearLayoutManager(this)
        binding.rvRules.adapter = adapter
    }

    private fun refreshRules() {
        val rules = store.getRulesForPackage(targetPackage)
        val locked = store.isLockdownActive()

        binding.btnAddRule.isEnabled = !locked
        adapter.submitList(rules, locked)

        binding.tvEmptyRules.visibility = if (rules.isEmpty()) View.VISIBLE else View.GONE
        binding.rvRules.visibility = if (rules.isEmpty()) View.GONE else View.VISIBLE

        val rulePaused = !store.isPackageRuleEnabled(targetPackage)
        if (rulePaused) {
            binding.tvLiveStatus.setText(R.string.schedule_paused)
            binding.tvLiveStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.tvLiveStatus.setBackgroundColor(ContextCompat.getColor(this, R.color.surface_stroke))
        } else {
            val blockedNow = BlockedAppsStore.shouldBlockByRules(rules, Calendar.getInstance())
            if (blockedNow) {
                binding.tvLiveStatus.setText(R.string.schedule_status_blocked_now)
                binding.tvLiveStatus.setTextColor(ContextCompat.getColor(this, R.color.badge_block_text))
                binding.tvLiveStatus.setBackgroundColor(ContextCompat.getColor(this, R.color.badge_block_bg))
            } else {
                binding.tvLiveStatus.setText(R.string.schedule_status_allowed_now)
                binding.tvLiveStatus.setTextColor(ContextCompat.getColor(this, R.color.badge_allow_text))
                binding.tvLiveStatus.setBackgroundColor(ContextCompat.getColor(this, R.color.badge_allow_bg))
            }
        }
    }

    private fun showAddRuleDialog() {
        val dialogBinding = DialogAddScheduleRuleBinding.inflate(layoutInflater)
        var startMinutes = 9 * 60
        var endMinutes = 12 * 60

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

                store.addRule(
                    targetPackage,
                    TimeWindowRule(
                        type = type,
                        startMinutes = startMinutes,
                        endMinutes = endMinutes,
                        days = days,
                        enabled = true
                    )
                )
                refreshRules()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private class ScheduleRulesAdapter(
        private val onToggle: (TimeWindowRule, Boolean) -> Unit,
        private val onDelete: (TimeWindowRule) -> Unit
    ) : RecyclerView.Adapter<ScheduleRulesAdapter.ViewHolder>() {

        private var items: List<TimeWindowRule> = emptyList()
        private var locked: Boolean = false

        fun submitList(newItems: List<TimeWindowRule>, isLocked: Boolean) {
            items = newItems
            locked = isLocked
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemScheduleRuleBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val rule = items[position]
            val ctx = holder.itemView.context
            with(holder.binding) {
                if (rule.type == ScheduleRuleType.ALLOW) {
                    tvRuleBadge.setText(R.string.schedule_rule_allow)
                    tvRuleBadge.setTextColor(ContextCompat.getColor(ctx, R.color.badge_allow_text))
                    tvRuleBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.badge_allow_bg))
                } else {
                    tvRuleBadge.setText(R.string.schedule_rule_block)
                    tvRuleBadge.setTextColor(ContextCompat.getColor(ctx, R.color.badge_block_text))
                    tvRuleBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.badge_block_bg))
                }

                tvTimeRange.text = rule.formatTimeRange()
                tvDaysSummary.text = rule.formatDaysSummary()

                switchRuleEnabled.setOnCheckedChangeListener(null)
                switchRuleEnabled.isChecked = rule.enabled
                switchRuleEnabled.isEnabled = !locked
                switchRuleEnabled.setOnCheckedChangeListener { _, isChecked ->
                    onToggle(rule, isChecked)
                }

                btnDeleteRule.isEnabled = !locked
                btnDeleteRule.alpha = if (locked) 0.4f else 1f
                btnDeleteRule.setOnClickListener {
                    onDelete(rule)
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(val binding: ItemScheduleRuleBinding) :
            RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
    }
}

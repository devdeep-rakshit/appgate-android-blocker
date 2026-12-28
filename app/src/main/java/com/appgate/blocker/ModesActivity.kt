package com.appgate.blocker

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.appgate.blocker.databinding.ActivityModesBinding
import com.appgate.blocker.databinding.ItemFocusModeBinding

class ModesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityModesBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: ModesAdapter

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            store.isWebsiteBlockerEnabled = true
            WebsiteBlockerVpnService.start(this)
        } else {
            Toast.makeText(this, R.string.web_vpn_denied, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = BlockedAppsStore(this)
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = ModesAdapter(
            onToggleActive = { mode, isActive ->
                if (store.isLockdownActive()) {
                    Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                    return@ModesAdapter
                }
                if (isActive) {
                    store.activeFocusModeId = null
                    Toast.makeText(this, R.string.mode_deactivated_toast, Toast.LENGTH_SHORT).show()
                } else {
                    store.activeFocusModeId = mode.id
                    Toast.makeText(
                        this,
                        getString(R.string.mode_activated_toast, mode.name),
                        Toast.LENGTH_SHORT
                    ).show()
                    if (mode.blockWebsites) {
                        ensureVpnStarted()
                    }
                }
                refreshModes()
            },
            onEdit = { mode ->
                if (store.isLockdownActive()) {
                    Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                    return@ModesAdapter
                }
                val intent = Intent(this, ModeEditorActivity::class.java).apply {
                    putExtra(ModeEditorActivity.EXTRA_MODE_ID, mode.id)
                }
                startActivity(intent)
            }
        )

        binding.rvModes.layoutManager = LinearLayoutManager(this)
        binding.rvModes.adapter = adapter

        binding.btnAddCustomMode.setOnClickListener {
            if (store.isLockdownActive()) {
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startActivity(Intent(this, ModeEditorActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshModes()
    }

    private fun ensureVpnStarted() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            store.isWebsiteBlockerEnabled = true
            WebsiteBlockerVpnService.start(this)
        }
    }

    private fun refreshModes() {
        val modes = store.getFocusModes()
        val activeId = store.activeFocusModeId
        val locked = store.isLockdownActive()
        binding.btnAddCustomMode.isEnabled = !locked
        adapter.submitList(modes, activeId, locked)
    }

    private class ModesAdapter(
        private val onToggleActive: (FocusMode, Boolean) -> Unit,
        private val onEdit: (FocusMode) -> Unit
    ) : RecyclerView.Adapter<ModesAdapter.ViewHolder>() {

        private var items: List<FocusMode> = emptyList()
        private var activeId: String? = null
        private var locked: Boolean = false

        fun submitList(newItems: List<FocusMode>, currentActiveId: String?, isLocked: Boolean) {
            items = newItems
            activeId = currentActiveId
            locked = isLocked
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemFocusModeBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val mode = items[position]
            val ctx = holder.itemView.context
            val isActive = mode.id == activeId

            with(holder.binding) {
                tvModeName.text = mode.name
                tvActiveBadge.visibility = if (isActive) View.VISIBLE else View.GONE

                if (mode.type == FocusModeType.WHITELIST) {
                    tvTypeBadge.setText(R.string.modes_whitelist_badge)
                    tvTypeBadge.setTextColor(ContextCompat.getColor(ctx, R.color.badge_allow_text))
                    tvTypeBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.badge_allow_bg))
                } else {
                    tvTypeBadge.setText(R.string.modes_blacklist_badge)
                    tvTypeBadge.setTextColor(ContextCompat.getColor(ctx, R.color.badge_block_text))
                    tvTypeBadge.setBackgroundColor(ContextCompat.getColor(ctx, R.color.badge_block_bg))
                }

                tvAppsCount.text = ctx.getString(R.string.modes_apps_count, mode.packages.size)
                tvWebFlag.visibility = if (mode.blockWebsites) View.VISIBLE else View.GONE

                val activeRuleCount = mode.scheduleRules.count { it.enabled }
                if (activeRuleCount > 0) {
                    val stateLabel = if (mode.scheduleEnabled) "Auto-Schedule ON" else "Schedule OFF"
                    val summary = mode.scheduleRules.filter { it.enabled }
                        .joinToString(", ") {
                            val tag = if (it.type == ScheduleRuleType.ALLOW) "Allow" else "Block"
                            "$tag ${it.formatTimeRange()}"
                        }
                    tvScheduleSummary.text = "$stateLabel • $summary"
                    tvScheduleSummary.visibility = View.VISIBLE
                } else {
                    tvScheduleSummary.visibility = View.GONE
                }

                cardMode.strokeColor = ContextCompat.getColor(
                    ctx,
                    if (isActive) R.color.primary else R.color.surface_stroke
                )
                cardMode.strokeWidth = if (isActive) 3 else 1

                btnToggleActive.setText(if (isActive) R.string.modes_deactivate else R.string.modes_activate)
                btnToggleActive.isEnabled = !locked
                btnToggleActive.setOnClickListener {
                    onToggleActive(mode, isActive)
                }

                btnEditMode.isEnabled = !locked
                btnEditMode.setOnClickListener {
                    onEdit(mode)
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(val binding: ItemFocusModeBinding) :
            RecyclerView.ViewHolder(binding.root)
    }
}

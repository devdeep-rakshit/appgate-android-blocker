package com.appgate.blocker

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.appgate.blocker.databinding.ActivityMainBinding
import com.appgate.blocker.databinding.ItemBlockedAppBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: BlockedAppsAdapter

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
        updateServiceStatus()
        refreshBlockedList()
    }

    private fun setupRecyclerView() {
        adapter = BlockedAppsAdapter(
            onToggleRule = { pkg, enabled ->
                store.setPackageRuleEnabled(pkg, enabled)
            },
            onDelete = { pkg ->
                store.removePackage(pkg)
                refreshBlockedList()
                Toast.makeText(this, getString(R.string.removed_package, pkg), Toast.LENGTH_SHORT).show()
            }
        )
        binding.rvBlockedApps.layoutManager = LinearLayoutManager(this)
        binding.rvBlockedApps.adapter = adapter
    }

    private fun setupControls() {
        binding.switchMasterEnabled.isChecked = store.isMasterEnabled
        binding.switchMasterEnabled.setOnCheckedChangeListener { _, isChecked ->
            store.isMasterEnabled = isChecked
        }

        binding.btnAccessibilitySettings.setOnClickListener {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivity(intent)
        }

        // Restore selected block mode
        when (store.blockMode) {
            BlockMode.HOME_LAUNCHER -> binding.chipModeHome.isChecked = true
            BlockMode.BLOCK_SCREEN -> binding.chipModeScreen.isChecked = true
            BlockMode.BACK_ACTION -> binding.chipModeBack.isChecked = true
        }
        updateModeHint(store.blockMode)

        binding.chipGroupBlockMode.setOnCheckedStateChangeListener { _, checkedIds ->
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

    private fun updateModeHint(mode: BlockMode) {
        val hintRes = when (mode) {
            BlockMode.HOME_LAUNCHER -> R.string.mode_home_hint
            BlockMode.BLOCK_SCREEN -> R.string.mode_screen_hint
            BlockMode.BACK_ACTION -> R.string.mode_back_hint
        }
        binding.tvModeHint.setText(hintRes)
    }

    private fun addManualPackage() {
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
                BlockedAppItem(
                    packageName = pkg,
                    appLabel = label,
                    icon = icon,
                    isEnabled = store.isPackageRuleEnabled(pkg)
                )
            }

        adapter.submitList(items)
        binding.tvBlockedTitle.text = getString(R.string.blocked_list_title, items.size)
        binding.tvEmptyState.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.rvBlockedApps.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    data class BlockedAppItem(
        val packageName: String,
        val appLabel: String,
        val icon: Drawable?,
        val isEnabled: Boolean
    )

    private class BlockedAppsAdapter(
        private val onToggleRule: (String, Boolean) -> Unit,
        private val onDelete: (String) -> Unit
    ) : RecyclerView.Adapter<BlockedAppsAdapter.ViewHolder>() {

        private var items: List<BlockedAppItem> = emptyList()

        fun submitList(newItems: List<BlockedAppItem>) {
            items = newItems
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
            with(holder.binding) {
                tvAppName.text = item.appLabel
                tvPackageName.text = item.packageName
                if (item.icon != null) {
                    ivAppIcon.setImageDrawable(item.icon)
                } else {
                    ivAppIcon.setImageResource(R.drawable.ic_app_placeholder)
                }

                switchRuleEnabled.setOnCheckedChangeListener(null)
                switchRuleEnabled.isChecked = item.isEnabled
                switchRuleEnabled.setOnCheckedChangeListener { _, isChecked ->
                    onToggleRule(item.packageName, isChecked)
                }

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

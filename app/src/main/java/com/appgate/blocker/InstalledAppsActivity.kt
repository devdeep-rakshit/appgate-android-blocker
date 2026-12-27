package com.appgate.blocker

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
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.appgate.blocker.databinding.ActivityInstalledAppsBinding
import com.appgate.blocker.databinding.ItemInstalledAppBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class InstalledAppsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInstalledAppsBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: InstalledAppsAdapter

    private var allApps: List<AppEntry> = emptyList()
    private var defaultLauncherPackage: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityInstalledAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = BlockedAppsStore(this)
        defaultLauncherPackage = BlockedAppsStore.getDefaultLauncherPackage(this)

        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = InstalledAppsAdapter { entry, blocked ->
            if (store.isLockdownActive()) {
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                applyFilter()
                return@InstalledAppsAdapter
            }
            if (entry.packageName == packageName) {
                Toast.makeText(this, R.string.error_self_package, Toast.LENGTH_SHORT).show()
                applyFilter()
                return@InstalledAppsAdapter
            }
            if (defaultLauncherPackage != null && entry.packageName == defaultLauncherPackage) {
                Toast.makeText(this, R.string.error_launcher_package, Toast.LENGTH_SHORT).show()
                applyFilter()
                return@InstalledAppsAdapter
            }
            if (blocked) {
                store.addPackage(entry.packageName)
            } else {
                store.removePackage(entry.packageName)
            }
        }

        binding.rvInstalledApps.layoutManager = LinearLayoutManager(this)
        binding.rvInstalledApps.adapter = adapter

        binding.switchSystemApps.setOnCheckedChangeListener { _, _ ->
            applyFilter()
        }

        binding.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                applyFilter()
            }
        })

        loadInstalledApps()
    }

    private fun loadInstalledApps() {
        binding.progressLoading.visibility = View.VISIBLE
        binding.rvInstalledApps.visibility = View.GONE

        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pm = packageManager
                val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstalledApplications(0)
                }

                packages
                    .filter { it.packageName != packageName }
                    .map { info ->
                        val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                        AppEntry(
                            packageName = info.packageName,
                            label = pm.getApplicationLabel(info).toString(),
                            icon = pm.getApplicationIcon(info),
                            isSystemApp = isSystem
                        )
                    }
                    .sortedBy { it.label.lowercase() }
            }

            allApps = loaded
            binding.progressLoading.visibility = View.GONE
            binding.rvInstalledApps.visibility = View.VISIBLE
            applyFilter()
        }
    }

    private fun applyFilter() {
        val query = binding.etSearchApps.text?.toString()?.trim()?.lowercase().orEmpty()
        val includeSystem = binding.switchSystemApps.isChecked
        val blockedSet = store.getBlockedPackages()
        val locked = store.isLockdownActive()

        val filtered = allApps.filter { entry ->
            val matchesSystem = includeSystem || !entry.isSystemApp
            val matchesQuery = query.isEmpty() ||
                entry.label.lowercase().contains(query) ||
                entry.packageName.lowercase().contains(query)
            matchesSystem && matchesQuery
        }

        binding.tvAppCount.text = "${filtered.size} apps"
        adapter.submitList(filtered, blockedSet, locked)
    }

    data class AppEntry(
        val packageName: String,
        val label: String,
        val icon: Drawable,
        val isSystemApp: Boolean
    )

    private class InstalledAppsAdapter(
        private val onToggleBlocked: (AppEntry, Boolean) -> Unit
    ) : RecyclerView.Adapter<InstalledAppsAdapter.ViewHolder>() {

        private var items: List<AppEntry> = emptyList()
        private var blockedSet: Set<String> = emptySet()
        private var locked: Boolean = false

        fun submitList(newItems: List<AppEntry>, newBlocked: Set<String>, isLocked: Boolean) {
            items = newItems
            blockedSet = newBlocked
            locked = isLocked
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
                switchBlocked.isChecked = blockedSet.contains(entry.packageName)
                switchBlocked.isEnabled = !locked
                switchBlocked.setOnCheckedChangeListener { _, isChecked ->
                    onToggleBlocked(entry, isChecked)
                    if (!locked) {
                        blockedSet = if (isChecked) {
                            blockedSet + entry.packageName
                        } else {
                            blockedSet - entry.packageName
                        }
                    }
                }

                root.setOnClickListener {
                    if (locked) {
                        Toast.makeText(
                            holder.itemView.context,
                            R.string.lockdown_blocked_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        switchBlocked.isChecked = !switchBlocked.isChecked
                    }
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(val binding: ItemInstalledAppBinding) :
            RecyclerView.ViewHolder(binding.root)
    }
}

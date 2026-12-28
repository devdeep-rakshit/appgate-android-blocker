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
import com.appgate.blocker.databinding.ActivityModeEditorBinding
import com.appgate.blocker.databinding.ItemInstalledAppBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class ModeEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityModeEditorBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: SelectAppsAdapter

    private var existingMode: FocusMode? = null
    private var selectedPackages: MutableSet<String> = mutableSetOf()
    private var allApps: List<AppEntry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModeEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = BlockedAppsStore(this)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val modeId = intent.getStringExtra(EXTRA_MODE_ID)
        existingMode = store.getFocusModeById(modeId)

        existingMode?.let { mode ->
            binding.etModeName.setText(mode.name)
            if (mode.type == FocusModeType.BLACKLIST) {
                binding.chipBlacklist.isChecked = true
            } else {
                binding.chipWhitelist.isChecked = true
            }
            binding.switchBlockWebsites.isChecked = mode.blockWebsites
            selectedPackages = mode.packages.toMutableSet()
            binding.btnDeleteMode.visibility = if (mode.isBuiltIn) View.GONE else View.VISIBLE
        } ?: run {
            binding.toolbar.title = "New Custom Mode"
            binding.chipWhitelist.isChecked = true
            binding.switchBlockWebsites.isChecked = false
            binding.btnDeleteMode.visibility = View.GONE
        }

        adapter = SelectAppsAdapter { pkg, selected ->
            if (selected) selectedPackages.add(pkg) else selectedPackages.remove(pkg)
        }
        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter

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

    private fun saveMode() {
        val name = binding.etModeName.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            Toast.makeText(this, R.string.mode_name_required, Toast.LENGTH_SHORT).show()
            return
        }
        val type = if (binding.chipBlacklist.isChecked) {
            FocusModeType.BLACKLIST
        } else {
            FocusModeType.WHITELIST
        }
        val updated = FocusMode(
            id = existingMode?.id ?: UUID.randomUUID().toString(),
            name = name,
            type = type,
            packages = selectedPackages.toSet(),
            isBuiltIn = existingMode?.isBuiltIn ?: false,
            blockWebsites = binding.switchBlockWebsites.isChecked
        )
        store.upsertFocusMode(updated)
        Toast.makeText(this, R.string.mode_saved_toast, Toast.LENGTH_SHORT).show()
        finish()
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

                packages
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
                    .sortedWith(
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

package com.appgate.blocker

import android.app.Activity
import android.net.VpnService
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.appgate.blocker.databinding.ActivityWebsiteBlockerBinding
import com.appgate.blocker.databinding.ItemBlockedDomainBinding

class WebsiteBlockerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebsiteBlockerBinding
    private lateinit var store: BlockedAppsStore
    private lateinit var adapter: DomainsAdapter

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            store.isWebsiteBlockerEnabled = true
            WebsiteBlockerVpnService.start(this)
        } else {
            store.isWebsiteBlockerEnabled = false
            Toast.makeText(this, R.string.web_vpn_denied, Toast.LENGTH_SHORT).show()
        }
        refreshUI()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebsiteBlockerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = BlockedAppsStore(this)
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = DomainsAdapter { domain ->
            if (store.isLockdownActive()) {
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                return@DomainsAdapter
            }
            store.removeBlockedDomain(domain)
            Toast.makeText(this, getString(R.string.web_removed_domain, domain), Toast.LENGTH_SHORT).show()
            refreshUI()
        }
        binding.rvDomains.layoutManager = LinearLayoutManager(this)
        binding.rvDomains.adapter = adapter

        binding.switchWebBlocker.setOnClickListener {
            val wantEnabled = binding.switchWebBlocker.isChecked
            if (!wantEnabled && store.isLockdownActive()) {
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                refreshUI()
                return@setOnClickListener
            }
            if (wantEnabled) {
                val prepareIntent = VpnService.prepare(this)
                if (prepareIntent != null) {
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    store.isWebsiteBlockerEnabled = true
                    WebsiteBlockerVpnService.start(this)
                    refreshUI()
                }
            } else {
                store.isWebsiteBlockerEnabled = false
                WebsiteBlockerVpnService.stop(this)
                refreshUI()
            }
        }

        binding.btnAddDomain.setOnClickListener {
            addDomain()
        }

        binding.etDomain.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addDomain()
                true
            } else {
                false
            }
        }

        binding.btnRestoreDefaults.setOnClickListener {
            if (store.isLockdownActive()) {
                Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            store.restoreDefaultBlockedDomains()
            Toast.makeText(this, R.string.web_defaults_restored, Toast.LENGTH_SHORT).show()
            refreshUI()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUI()
    }

    private fun addDomain() {
        if (store.isLockdownActive()) {
            Toast.makeText(this, R.string.lockdown_blocked_toast, Toast.LENGTH_SHORT).show()
            return
        }
        val raw = binding.etDomain.text?.toString().orEmpty()
        val normalized = BlockedAppsStore.normalizeDomain(raw)
        if (normalized == null) {
            Toast.makeText(this, R.string.web_invalid_domain, Toast.LENGTH_SHORT).show()
            return
        }
        val added = store.addBlockedDomain(normalized)
        if (added != null) {
            binding.etDomain.text?.clear()
            Toast.makeText(this, getString(R.string.web_added_domain, added), Toast.LENGTH_SHORT).show()
            refreshUI()
        } else {
            Toast.makeText(this, getString(R.string.web_already_domain, normalized), Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshUI() {
        val domains = store.getBlockedDomains().sorted()
        val enabled = store.isWebsiteBlockerEnabled
        val locked = store.isLockdownActive()

        binding.switchWebBlocker.isChecked = enabled
        binding.switchWebBlocker.isEnabled = !(locked && enabled)

        binding.tvVpnStatus.text = if (enabled) {
            getString(R.string.web_blocker_on_sub, domains.size)
        } else {
            getString(R.string.web_blocker_off_sub)
        }

        binding.etDomain.isEnabled = !locked
        binding.btnAddDomain.isEnabled = !locked
        binding.btnRestoreDefaults.isEnabled = !locked
        binding.tvDomainsHeader.text = getString(R.string.web_domains_count, domains.size)

        adapter.submitList(domains, locked)
    }

    private class DomainsAdapter(
        private val onDelete: (String) -> Unit
    ) : RecyclerView.Adapter<DomainsAdapter.ViewHolder>() {

        private var items: List<String> = emptyList()
        private var locked: Boolean = false

        fun submitList(newItems: List<String>, isLocked: Boolean) {
            items = newItems
            locked = isLocked
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemBlockedDomainBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val domain = items[position]
            with(holder.binding) {
                tvDomain.text = domain
                btnDeleteDomain.isEnabled = !locked
                btnDeleteDomain.alpha = if (locked) 0.35f else 1f
                btnDeleteDomain.setOnClickListener {
                    onDelete(domain)
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(val binding: ItemBlockedDomainBinding) :
            RecyclerView.ViewHolder(binding.root)
    }
}

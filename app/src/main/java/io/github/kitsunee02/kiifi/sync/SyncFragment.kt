/*
 * Copyright (c) 2026 kiifi contributors
 * SyncFragment.kt is part of kiifi.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.kitsunee02.kiifi.sync

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.navigation.fragment.findNavController
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import io.github.kitsunee02.kiifi.R
import io.github.kitsunee02.kiifi.databinding.FragmentSyncBinding
import io.github.kitsunee02.kiifi.ui.ViewBindingFragment
import io.github.kitsunee02.kiifi.util.collectImmediately
import io.github.kitsunee02.kiifi.util.showToast
import io.github.kitsunee02.kiifi.util.systemBarInsetsCompat

/** The screen for syncing music with a nearby device. It can be found while this is open. */
@AndroidEntryPoint
class SyncFragment : ViewBindingFragment<FragmentSyncBinding>() {
    @Inject lateinit var engine: SyncEngine
    @Inject lateinit var discovery: SyncDiscovery
    @Inject lateinit var storage: SyncStorage

    private var folderLauncher: ActivityResultLauncher<android.net.Uri?>? = null
    private var permissionLauncher: ActivityResultLauncher<String>? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        folderLauncher =
            registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) {
                    storage.setFolder(uri)
                    showFolder()
                }
            }
        permissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) {
                    startService()
                } else {
                    requireContext().showToast(R.string.err_sync_permission)
                }
            }
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentSyncBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentSyncBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.syncToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.syncContents.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(bottom = insets.systemBarInsetsCompat.bottom)
            insets
        }
        binding.syncFolder.setOnClickListener { folderLauncher?.launch(null) }
        binding.syncCancel.setOnClickListener { engine.cancel() }
        binding.syncConnect.setOnClickListener { connectManually() }
        showFolder()
        engine.screenOpen = true

        collectImmediately(engine.state, ::updateState)
        collectImmediately(discovery.peers, ::updatePeers)
        collectImmediately(discovery.address, ::updateAddress)

        // Android 17 and newer block the local network until the user allows it.
        if (
            Build.VERSION.SDK_INT >= 37 &&
                ContextCompat.checkSelfPermission(requireContext(), LOCAL_NETWORK) !=
                    PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher?.launch(LOCAL_NETWORK)
        } else {
            startService()
        }
    }

    override fun onDestroyBinding(binding: FragmentSyncBinding) {
        dialog?.dismiss()
        dialog = null
        engine.screenOpen = false
        // Leave a running transfer alone, but stop being visible once nothing is happening.
        if (!requireActivity().isChangingConfigurations && !engine.state.value.busy) {
            requireContext().stopService(Intent(requireContext(), SyncService::class.java))
        }
    }

    private fun startService() {
        val context = requireContext()
        ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
    }

    private fun showFolder() {
        requireBinding().syncFolder.text =
            storage.folderName?.let { getString(R.string.fmt_sync_folder, it) }
                ?: getString(R.string.lbl_sync_pick_folder)
    }

    private fun connectManually() {
        val text = requireBinding().syncAddressInput.text?.toString().orEmpty().trim()
        val host = text.substringBeforeLast(':')
        val port = text.substringAfterLast(':', "").toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) {
            requireContext().showToast(R.string.err_sync_address)
            return
        }
        engine.connect(host, port)
    }

    private fun updateState(state: SyncState) {
        val binding = requireBinding()
        binding.syncStatus.text = state.describe(requireContext())
        binding.syncProgress.isVisible = state.busy
        binding.syncCancel.isVisible = state.busy
        dialog?.dismiss()
        dialog = null
        if (state is SyncState.Incoming) {
            dialog =
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.lbl_local_sync)
                    .setMessage(state.describe(requireContext()))
                    .setCancelable(false)
                    .setPositiveButton(R.string.lbl_sync_accept) { _, _ ->
                        state.answer.complete(true)
                    }
                    .setNegativeButton(R.string.lbl_sync_decline) { _, _ ->
                        state.answer.complete(false)
                    }
                    .show()
        }
    }

    private fun updatePeers(peers: List<SyncPeer>) {
        val list = requireBinding().syncPeers
        list.removeAllViews()
        for (peer in peers) {
            val button = MaterialButton(requireContext())
            button.text = peer.name
            button.setOnClickListener { engine.connect(peer.host, peer.port) }
            list.addView(button)
        }
        requireBinding().syncNoPeers.isVisible = peers.isEmpty()
    }

    private fun updateAddress(address: String?) {
        requireBinding().syncAddress.text =
            if (address.isNullOrEmpty()) {
                getString(R.string.lng_sync_no_network)
            } else {
                getString(R.string.fmt_sync_address, address)
            }
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}

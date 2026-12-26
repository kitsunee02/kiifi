/*
 * Copyright (c) 2026 kiifi contributors
 * SyncDiscovery.kt is part of kiifi.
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

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet4Address
import java.net.NetworkInterface
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber as L

data class SyncPeer(val name: String, val host: String, val port: Int)

/** Finds other devices running kiifi on the same network. */
@Suppress("DEPRECATION")
@Singleton
class SyncDiscovery @Inject constructor(@ApplicationContext context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _peers = MutableStateFlow<List<SyncPeer>>(emptyList())
    val peers: StateFlow<List<SyncPeer>> = _peers
    private val _address = MutableStateFlow<String?>(null)
    /** This device's address, for typing into another device when discovery fails. */
    val address: StateFlow<String?> = _address

    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var ownName: String? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun start(name: String, port: Int) {
        stop()
        _address.value = localAddresses().joinToString("\n") { "$it:$port" }

        val info = NsdServiceInfo()
        info.serviceName = name
        info.serviceType = TYPE
        info.port = port
        registration =
            object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(info: NsdServiceInfo) {
                        // Android may rename us if the name is already taken.
                        ownName = info.serviceName
                        _peers.update { list -> list.filter { it.name != info.serviceName } }
                    }

                    override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                        L.w("Could not announce sync service: $error")
                    }

                    override fun onServiceUnregistered(info: NsdServiceInfo) {}

                    override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
                }
                .also { runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, it) } }

        discovery =
            object : NsdManager.DiscoveryListener {
                    override fun onServiceFound(info: NsdServiceInfo) {
                        if (info.serviceName != ownName) resolve(info)
                    }

                    override fun onServiceLost(info: NsdServiceInfo) {
                        _peers.update { list -> list.filter { it.name != info.serviceName } }
                    }

                    override fun onDiscoveryStarted(type: String) {}

                    override fun onDiscoveryStopped(type: String) {}

                    override fun onStartDiscoveryFailed(type: String, error: Int) {
                        L.w("Could not search for devices: $error")
                    }

                    override fun onStopDiscoveryFailed(type: String, error: Int) {}
                }
                .also {
                    runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, it) }
                }
    }

    fun stop() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        ownName = null
        synchronized(pending) { pending.clear() }
        _peers.value = emptyList()
        _address.value = null
    }

    // Older Android versions can only resolve one service at a time, so queue them.
    private fun resolve(info: NsdServiceInfo) {
        synchronized(pending) {
            pending.add(info)
            resolveNext()
        }
    }

    private fun resolveNext() {
        if (resolving) return
        val next = pending.removeFirstOrNull() ?: return
        resolving = true
        val listener =
            object : NsdManager.ResolveListener {
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress
                    if (host != null && info.serviceName != ownName) {
                        val peer = SyncPeer(info.serviceName, host, info.port)
                        _peers.update { list -> list.filter { it.name != peer.name } + peer }
                    }
                    done()
                }

                override fun onResolveFailed(info: NsdServiceInfo, error: Int) = done()

                private fun done() {
                    synchronized(pending) {
                        resolving = false
                        resolveNext()
                    }
                }
            }
        runCatching { nsd.resolveService(next, listener) }.onFailure { resolving = false }
    }

    private fun localAddresses() =
        runCatching {
                NetworkInterface.getNetworkInterfaces()
                    .toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .filter { it is Inet4Address && it.isSiteLocalAddress }
                    .mapNotNull { it.hostAddress }
            }
            .getOrDefault(emptyList())

    private companion object {
        const val TYPE = "_kiifi._tcp."
    }
}

/*
 * Copyright (c) 2026 kiifi contributors
 * SyncService.kt is part of kiifi.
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

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import io.github.kitsunee02.kiifi.R

/** Keeps syncing alive in the foreground, with the screen off if need be. */
@AndroidEntryPoint
class SyncService : Service() {
    @Inject lateinit var engine: SyncEngine
    @Inject lateinit var discovery: SyncDiscovery

    private val scope = CoroutineScope(Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("InlinedApi", "WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationManagerCompat.from(this)
            .createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(getString(R.string.lbl_local_sync))
                    .build(),
            )
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(engine.state.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (!started) {
            started = true
            val power = getSystemService(POWER_SERVICE) as PowerManager
            val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kiifi:sync")
            @Suppress("DEPRECATION")
            val lock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kiifi:sync")
            wakeLock = wake
            wifiLock = lock
            runCatching { discovery.start(engine.deviceName, engine.listen()) }
            scope.launch {
                engine.state.collect {
                    // Only hold the locks while files are actually being moved.
                    if (it.busy) {
                        if (!wake.isHeld) wake.acquire()
                        if (!lock.isHeld) lock.acquire()
                    } else {
                        release()
                        // Nothing left to do if the user already left the screen.
                        if (!engine.screenOpen) stopSelf()
                    }
                    @SuppressLint("MissingPermission")
                    runCatching {
                        NotificationManagerCompat.from(this@SyncService)
                            .notify(NOTIFICATION_ID, notification(it))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    // Android limits how long this kind of service may run.
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        release()
        discovery.stop()
        engine.stop()
    }

    private fun release() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
    }

    private fun notification(state: SyncState) =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_kiifi_24)
            .setContentTitle(getString(R.string.lbl_local_sync))
            .setContentText(state.describe(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private companion object {
        const val CHANNEL = "kiifi_sync"
        const val NOTIFICATION_ID = 0x51AC
    }
}

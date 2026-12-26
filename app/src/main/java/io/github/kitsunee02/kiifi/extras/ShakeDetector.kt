/*
 * Copyright (c) 2026 kiifi contributors
 * ShakeDetector.kt is part of kiifi.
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

package io.github.kitsunee02.kiifi.extras

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/** Calls [onShake] when the device is shaken firmly. */
class ShakeDetector(context: Context, private val onShake: () -> Unit) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var running = false
    private var lastShakeMs = 0L
    private var lastJoltMs = 0L

    fun start() {
        if (running || accelerometer == null) return
        sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_UI)
        running = true
    }

    fun stop() {
        if (!running) return
        sensorManager.unregisterListener(this)
        running = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = event.values
        if (sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH < THRESHOLD_G) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastShakeMs < COOLDOWN_MS) return
        // Require two jolts close together, so that a single bump does not skip the song.
        val gap = now - lastJoltMs
        if (gap > MAX_GAP_MS) {
            lastJoltMs = now
        } else if (gap > MIN_GAP_MS) {
            lastShakeMs = now
            lastJoltMs = 0
            onShake()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private companion object {
        const val THRESHOLD_G = 2.5f
        const val MIN_GAP_MS = 100L
        const val MAX_GAP_MS = 600L
        const val COOLDOWN_MS = 1500L
    }
}

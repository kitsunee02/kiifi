/*
 * Copyright (c) 2026 kiifi contributors
 * SleepTimer.kt is part of kiifi.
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

import android.os.SystemClock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.github.kitsunee02.kiifi.playback.state.PlaybackStateManager

/** Pauses playback once a chosen amount of time has passed. */
@Singleton
class SleepTimer @Inject constructor(private val playbackManager: PlaybackStateManager) {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var job: Job? = null
    private var endsAtMs = 0L

    /** Time left before playback pauses, or null if no timer is running. */
    val remainingMs: Long?
        get() =
            if (job?.isActive == true) {
                (endsAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            } else {
                null
            }

    fun start(minutes: Int) {
        cancel()
        endsAtMs = SystemClock.elapsedRealtime() + minutes * 60_000L
        job =
            scope.launch {
                while (SystemClock.elapsedRealtime() < endsAtMs) {
                    delay(1000.milliseconds)
                }
                playbackManager.playing(false)
            }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}

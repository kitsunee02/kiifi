/*
 * Copyright (c) 2026 kiifi contributors
 * ExtrasController.kt is part of kiifi.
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
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.github.kitsunee02.kiifi.music.resolve
import io.github.kitsunee02.kiifi.music.resolveNames
import io.github.kitsunee02.kiifi.musikr.Music
import io.github.kitsunee02.kiifi.playback.PlaybackSettings
import io.github.kitsunee02.kiifi.playback.state.PlaybackStateManager
import io.github.kitsunee02.kiifi.playback.state.Progression

/** Connects listening stats, shake to skip and the sleep timer to the playback session. */
class ExtrasController
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val playbackManager: PlaybackStateManager,
    private val playbackSettings: PlaybackSettings,
    private val stats: ListeningStats,
    private val sleepTimer: SleepTimer,
) : PlaybackStateManager.Listener, PlaybackSettings.Listener {
    private val scope = CoroutineScope(Dispatchers.Main)
    private val shakeDetector = ShakeDetector(context) { playbackManager.next() }
    private var tickJob: Job? = null
    private var trackedSong: Music.UID? = null
    private var heardMs = 0L
    private var counted = false

    fun attach() {
        playbackManager.addListener(this)
        playbackSettings.registerListener(this)
        update(playbackManager.progression.isPlaying)
    }

    fun release() {
        playbackSettings.unregisterListener(this)
        playbackManager.removeListener(this)
        update(false)
        sleepTimer.cancel()
    }

    override fun onProgressionChanged(progression: Progression) {
        update(progression.isPlaying)
    }

    override fun onShakeToSkipChanged() {
        update(playbackManager.progression.isPlaying)
    }

    override fun onSessionEnded() {
        update(false)
        sleepTimer.cancel()
    }

    private fun update(isPlaying: Boolean) {
        if (isPlaying && playbackSettings.shakeToSkip) {
            shakeDetector.start()
        } else {
            shakeDetector.stop()
        }

        if (!isPlaying) {
            tickJob?.cancel()
            tickJob = null
        } else if (tickJob == null) {
            tickJob =
                scope.launch {
                    while (true) {
                        delay(TICK_MS.milliseconds)
                        tick()
                    }
                }
        }
    }

    private fun tick() {
        val song = playbackManager.currentSong ?: return
        if (song.uid != trackedSong) {
            trackedSong = song.uid
            heardMs = 0
            counted = false
        }
        stats.addListeningTime(TICK_MS)
        heardMs += (TICK_MS * playbackSettings.playbackSpeed).toLong()
        // A play counts after 30 seconds, or half of a shorter song.
        if (!counted && heardMs >= minOf(30_000L, song.durationMs / 2)) {
            counted = true
            stats.recordPlay(
                song.uid.toString(),
                song.name.resolve(context),
                song.artists.resolveNames(context),
            )
        }
        // The same song going around again (repeat one) is a new play.
        if (heardMs >= song.durationMs) {
            heardMs = 0
            counted = false
        }
    }

    private companion object {
        const val TICK_MS = 1000L
    }
}

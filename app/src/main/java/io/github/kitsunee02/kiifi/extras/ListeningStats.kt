/*
 * Copyright (c) 2026 kiifi contributors
 * ListeningStats.kt is part of kiifi.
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
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

/** Play counts and listening time, stored only on this device. */
@Singleton
class ListeningStats @Inject constructor(@ApplicationContext context: Context) {
    data class Entry(val title: String, val artist: String, val plays: Int)

    private val prefs = context.getSharedPreferences("kiifi_stats", Context.MODE_PRIVATE)

    val totalMs: Long
        get() = prefs.getLong(KEY_TOTAL, 0)

    fun addListeningTime(ms: Long) {
        prefs.edit { putLong(KEY_TOTAL, totalMs + ms) }
    }

    fun recordPlay(id: String, title: String, artist: String) {
        val songs = readSongs()
        val plays = songs.optJSONObject(id)?.optInt(KEY_PLAYS) ?: 0
        songs.put(
            id,
            JSONObject().put(KEY_TITLE, title).put(KEY_ARTIST, artist).put(KEY_PLAYS, plays + 1),
        )
        prefs.edit { putString(KEY_SONGS, songs.toString()) }
    }

    fun mostPlayed(limit: Int): List<Entry> {
        val songs = readSongs()
        return songs
            .keys()
            .asSequence()
            .map {
                val song = songs.getJSONObject(it)
                Entry(
                    song.getString(KEY_TITLE),
                    song.getString(KEY_ARTIST),
                    song.getInt(KEY_PLAYS),
                )
            }
            .sortedByDescending { it.plays }
            .take(limit)
            .toList()
    }

    fun reset() {
        prefs.edit { clear() }
    }

    private fun readSongs() = JSONObject(prefs.getString(KEY_SONGS, null) ?: "{}")

    private companion object {
        const val KEY_TOTAL = "total_ms"
        const val KEY_SONGS = "songs"
        const val KEY_TITLE = "title"
        const val KEY_ARTIST = "artist"
        const val KEY_PLAYS = "plays"
    }
}

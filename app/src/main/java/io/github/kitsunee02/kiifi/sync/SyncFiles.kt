/*
 * Copyright (c) 2026 kiifi contributors
 * SyncFiles.kt is part of kiifi.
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

/** Rules for which files are synced and how two copies are recognised as the same. */
object SyncFiles {
    private val EXTENSIONS =
        setOf(
            "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "alac", "wv", "ape", "aiff",
            "dsf", "dff", "mka", "wma", "lrc",
        )
    private val COPY_SUFFIX = Regex(""" \(\d+\)(?=\.[^./]+$)""")

    fun isSyncable(name: String) =
        !name.startsWith(".") && name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    /**
     * Whether a path received from another device is safe to write. Anything that could escape the
     * sync folder is refused.
     */
    fun isSafePath(path: String): Boolean {
        val parts = path.split('/')
        return parts.all { it.isNotEmpty() && !it.startsWith(".") && '\\' !in it && '\u0000' !in it } &&
            isSyncable(parts.last())
    }

    /**
     * The "path and size" key. A " (2)" style suffix is ignored, otherwise two different songs
     * with the same name would be copied again on every sync.
     */
    fun pathKey(path: String, size: Long) = path.replace(COPY_SUFFIX, "").lowercase() + "|" + size
}

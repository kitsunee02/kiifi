/*
 * Copyright (c) 2026 kiifi contributors
 * SyncText.kt is part of kiifi.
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
import io.github.kitsunee02.kiifi.R

fun SyncState.describe(context: Context): String =
    when (this) {
        is SyncState.Idle -> context.getString(R.string.lng_sync_ready)
        is SyncState.Connecting -> context.getString(R.string.fmt_sync_connecting, pin)
        is SyncState.Incoming -> context.getString(R.string.fmt_sync_incoming, device, pin)
        is SyncState.Comparing -> context.getString(R.string.lng_sync_comparing)
        is SyncState.Transferring ->
            if (total != null) {
                context.getString(R.string.fmt_sync_progress_total, count, total, name)
            } else {
                context.getString(R.string.fmt_sync_progress, count, name)
            }
        is SyncState.Finished -> context.getString(R.string.fmt_sync_done, received, sent)
        is SyncState.Failed -> context.getString(R.string.fmt_sync_failed, reason)
    }

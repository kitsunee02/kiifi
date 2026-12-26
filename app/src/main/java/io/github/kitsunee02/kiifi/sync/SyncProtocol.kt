/*
 * Copyright (c) 2026 kiifi contributors
 * SyncProtocol.kt is part of kiifi.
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

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import org.json.JSONArray
import org.json.JSONObject

/** Frames of the form: 1 byte opcode, 4 byte length, payload. */
class SyncConnection(private val socket: Socket) {
    class Frame(val op: Int, val data: ByteArray) {
        fun json() = JSONObject(String(data, Charsets.UTF_8))

        fun jsonArray() = JSONArray(String(data, Charsets.UTF_8))
    }

    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

    var timeoutMs: Int
        get() = socket.soTimeout
        set(value) {
            socket.soTimeout = value
        }

    fun send(op: Int, data: ByteArray = ByteArray(0), length: Int = data.size) {
        output.writeByte(op)
        output.writeInt(length)
        output.write(data, 0, length)
        // File chunks are buffered, everything else should go out at once.
        if (op != FILE_CHUNK) output.flush()
    }

    fun send(op: Int, text: String) = send(op, text.toByteArray(Charsets.UTF_8))

    /** Read the next frame, refusing anything longer than [max] before allocating it. */
    fun receive(max: Int = MAX_CONTROL): Frame {
        val op = input.readUnsignedByte()
        val length = input.readInt()
        if (length < 0 || length > max) throw IOException("The other device sent too much data")
        val data = ByteArray(length)
        input.readFully(data)
        if (op == CANCEL) {
            throw IOException(String(data, Charsets.UTF_8).ifEmpty { "Cancelled" })
        }
        return Frame(op, data)
    }

    fun expect(op: Int, max: Int = MAX_CONTROL): Frame {
        val frame = receive(max)
        if (frame.op != op) throw IOException("Unexpected reply from the other device")
        return frame
    }

    fun close() = socket.close()

    companion object {
        const val VERSION = 1
        const val HELLO = 1
        const val ACCEPT = 2
        const val REJECT = 3
        const val MANIFEST = 4
        const val PULL_REQUEST = 5
        const val FILE_META = 6
        const val FILE_CHUNK = 7
        const val FILE_END = 8
        const val PHASE_DONE = 9
        const val CANCEL = 10

        const val CHUNK = 64 * 1024
        const val MAX_HELLO = 4 * 1024
        const val MAX_CONTROL = 16 * 1024 * 1024
    }
}

/*
 * Copyright (c) 2026 kiifi contributors
 * SyncEngine.kt is part of kiifi.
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

import android.os.Build
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import io.github.kitsunee02.kiifi.music.MusicRepository
import io.github.kitsunee02.kiifi.sync.SyncConnection.Companion as Wire

sealed interface SyncState {
    data object Idle : SyncState

    data class Connecting(val pin: String) : SyncState

    class Incoming(val device: String, val pin: String, val answer: CompletableDeferred<Boolean>) :
        SyncState

    data object Comparing : SyncState

    data class Transferring(val count: Int, val total: Int?, val name: String) : SyncState

    data class Finished(val received: Int, val sent: Int) : SyncState

    data class Failed(val reason: String) : SyncState

    val busy
        get() = this is Connecting || this is Incoming || this is Comparing || this is Transferring
}

/** Runs one sync session at a time, either as the device that asks or the one that answers. */
@Singleton
class SyncEngine
@Inject
constructor(
    private val storage: SyncStorage,
    private val musicRepository: MusicRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state

    private var server: ServerSocket? = null
    private var serverJob: Job? = null
    @Volatile private var connection: SyncConnection? = null

    val deviceName: String = Build.MODEL

    /** Whether the sync screen is showing. */
    @Volatile var screenOpen = false

    /** Start listening, and return the port in use. */
    @Synchronized
    fun listen(): Int {
        server?.let {
            return it.localPort
        }
        val socket = runCatching { ServerSocket(PORT) }.getOrElse { ServerSocket(0) }
        server = socket
        serverJob =
            scope.launch {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    launch { respond(client) }
                }
            }
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        cancel()
        server?.close()
        server = null
        serverJob?.cancel()
    }

    fun cancel() {
        (_state.value as? SyncState.Incoming)?.answer?.complete(false)
        connection?.close()
    }

    @Synchronized
    private fun claim(next: SyncState): Boolean {
        if (_state.value.busy) return false
        _state.value = next
        return true
    }

    /** Ask another device to sync with this one. */
    fun connect(host: String, port: Int) {
        val pin = (1000 + SecureRandom().nextInt(9000)).toString()
        if (!claim(SyncState.Connecting(pin))) return
        scope.launch {
            val socket = Socket()
            run(socket) {
                socket.connect(InetSocketAddress(host, port), 10_000)
                initiate(SyncConnection(socket).also { connection = it }, pin)
            }
        }
    }

    private inline fun run(socket: Socket, block: () -> SyncState.Finished) {
        try {
            _state.value = block()
        } catch (e: Exception) {
            runCatching { connection?.send(Wire.CANCEL, e.message ?: "") }
            _state.value = SyncState.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            connection = null
            runCatching { socket.close() }
        }
    }

    private fun initiate(wire: SyncConnection, pin: String): SyncState.Finished {
        val byContent = storage.useContentMatch
        // Check the folder before asking the other person to accept.
        if (storage.folder == null) throw IOException("Pick a music folder first")
        wire.timeoutMs = 90_000
        wire.send(
            Wire.HELLO,
            JSONObject()
                .put("v", Wire.VERSION)
                .put("device", deviceName)
                .put("content", byContent)
                .put("pin", pin)
                .toString(),
        )
        val reply = wire.receive(Wire.MAX_HELLO)
        if (reply.op != Wire.ACCEPT) throw IOException("The other device declined")

        _state.value = SyncState.Comparing
        // A first content fingerprint of a large library can take several minutes.
        wire.timeoutMs = 10 * 60_000
        val session = storage.openFolder(byContent)
        val theirs = readManifest(wire.expect(Wire.MANIFEST).jsonArray())
        wire.send(Wire.MANIFEST, manifest(session))

        val myKeys = session.entries.values.mapTo(mutableSetOf()) { it.key }
        val theirKeys = theirs.mapTo(mutableSetOf()) { it.key }
        val pull = theirs.filter { it.key !in myKeys }.distinctBy { it.key }
        val push = session.entries.values.filter { it.key !in theirKeys }.distinctBy { it.key }
        val total = pull.size + push.size

        wire.send(
            Wire.PULL_REQUEST,
            JSONObject().put("paths", JSONArray(pull.map { it.path })).toString(),
        )
        val received = receiveFiles(wire, session, total, 0)
        session.announce()
        refreshLibrary(session)
        sendFiles(wire, session, push, total, received)
        // Wait until the other side has saved everything.
        wire.expect(Wire.PHASE_DONE)
        return SyncState.Finished(received, push.size)
    }

    private fun respond(socket: Socket) {
        var claimed = false
        try {
            val wire = SyncConnection(socket)
            wire.timeoutMs = 15_000
            val hello = wire.expect(Wire.HELLO, Wire.MAX_HELLO).json()
            val answer = CompletableDeferred<Boolean>()
            val request =
                SyncState.Incoming(
                    hello.getString("device").take(40),
                    hello.getString("pin").take(4),
                    answer,
                )
            claimed = hello.getInt("v") == Wire.VERSION && claim(request)
            if (!claimed) {
                wire.send(Wire.REJECT)
                socket.close()
                return
            }
            connection = wire
            run(socket) {
                val accepted = runBlocking { withTimeoutOrNull(60_000) { answer.await() } }
                if (accepted != true) {
                    wire.send(Wire.REJECT)
                    throw IOException("Request declined")
                }
                wire.send(Wire.ACCEPT, JSONObject().put("device", deviceName).toString())
                serve(wire, hello.getBoolean("content"))
            }
        } catch (e: Exception) {
            // A stray or broken connection that never became a session.
            if (claimed) _state.value = SyncState.Failed(e.message ?: "")
            runCatching { socket.close() }
        }
    }

    private fun serve(wire: SyncConnection, byContent: Boolean): SyncState.Finished {
        _state.value = SyncState.Comparing
        wire.timeoutMs = 10 * 60_000
        val session = storage.openFolder(byContent)
        wire.send(Wire.MANIFEST, manifest(session))
        wire.expect(Wire.MANIFEST)

        val paths = wire.expect(Wire.PULL_REQUEST).json().getJSONArray("paths")
        // Only files that are in the sync folder can be asked for.
        val wanted = (0 until paths.length()).mapNotNull { session.entries[paths.getString(it)] }
        sendFiles(wire, session, wanted, null, 0)
        val received = receiveFiles(wire, session, null, wanted.size)
        session.announce()
        refreshLibrary(session)
        wire.send(Wire.PHASE_DONE)
        return SyncState.Finished(received, wanted.size)
    }

    private class Remote(val path: String, val key: String)

    private fun manifest(session: SyncStorage.Session): String {
        val array = JSONArray()
        for (entry in session.entries.values) {
            array.put(JSONObject().put("p", entry.path).put("s", entry.size).put("k", entry.key))
        }
        return array.toString()
    }

    private fun readManifest(array: JSONArray) =
        (0 until array.length()).map {
            val item = array.getJSONObject(it)
            Remote(item.getString("p"), item.getString("k"))
        }

    private fun sendFiles(
        wire: SyncConnection,
        session: SyncStorage.Session,
        files: List<SyncStorage.Entry>,
        total: Int?,
        before: Int,
    ) {
        val buffer = ByteArray(Wire.CHUNK)
        files.forEachIndexed { index, entry ->
            _state.value =
                SyncState.Transferring(before + index + 1, total, entry.path.substringAfterLast('/'))
            wire.send(
                Wire.FILE_META,
                JSONObject().put("p", entry.path).put("s", entry.size).toString(),
            )
            session.open(entry).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    wire.send(Wire.FILE_CHUNK, buffer, read)
                }
            }
            wire.send(Wire.FILE_END)
        }
        wire.send(Wire.PHASE_DONE)
    }

    private fun receiveFiles(
        wire: SyncConnection,
        session: SyncStorage.Session,
        total: Int?,
        before: Int,
    ): Int {
        var count = 0
        while (true) {
            val frame = wire.receive()
            if (frame.op == Wire.PHASE_DONE) return count
            if (frame.op != Wire.FILE_META) throw IOException("Unexpected data")
            val meta = frame.json()
            val path = meta.getString("p")
            val size = meta.getLong("s")
            _state.value =
                SyncState.Transferring(before + count + 1, total, path.substringAfterLast('/'))
            session.create(path, size) { output ->
                var written = 0L
                while (true) {
                    val chunk = wire.receive(Wire.CHUNK)
                    if (chunk.op == Wire.FILE_END) break
                    written += chunk.data.size
                    if (chunk.op != Wire.FILE_CHUNK || written > size) {
                        throw IOException("Unexpected data")
                    }
                    output.write(chunk.data)
                }
                written
            }
            count++
        }
    }

    private fun refreshLibrary(session: SyncStorage.Session) {
        if (session.receivedCount > 0) musicRepository.requestIndex(true)
    }

    private companion object {
        const val PORT = 48291
    }
}

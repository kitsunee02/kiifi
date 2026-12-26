/*
 * Copyright (c) 2026 kiifi contributors
 * SyncStorage.kt is part of kiifi.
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
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject
import io.github.kitsunee02.kiifi.R

/** Reads and writes the folder the user picked for syncing. */
@Singleton
class SyncStorage @Inject constructor(@ApplicationContext private val context: Context) {
    class Entry(val path: String, val size: Long, val key: String, val uri: Uri)

    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val resolver = context.contentResolver

    val folder: Uri?
        get() =
            prefs
                .getString(context.getString(R.string.set_key_sync_folder), null)
                ?.toUri()
                ?.takeIf { uri ->
                    resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
                }

    val folderName: String?
        get() = folder?.let { DocumentsContract.getTreeDocumentId(it).substringAfter(':') }

    val useContentMatch: Boolean
        get() = prefs.getInt(context.getString(R.string.set_key_sync_match_mode), 0) == 1

    fun setFolder(uri: Uri) {
        resolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        prefs.edit { putString(context.getString(R.string.set_key_sync_folder), uri.toString()) }
    }

    /** Open the folder for one sync session. */
    fun openFolder(byContent: Boolean) =
        Session(folder ?: throw IOException("Pick a music folder first"), byContent)

    inner class Session(private val tree: Uri, byContent: Boolean) {
        private val dirs = mutableMapOf("" to DocumentsContract.getTreeDocumentId(tree))
        private val names = mutableMapOf<String, MutableSet<String>>()
        private val received = mutableListOf<String>()
        val entries: Map<String, Entry> = scan(byContent)

        val receivedCount
            get() = received.size

        private fun scan(byContent: Boolean): Map<String, Entry> {
            val cacheFile = File(context.cacheDir, "kiifi_sync_hashes.json")
            val cache =
                runCatching { JSONObject(cacheFile.readText()) }.getOrElse { JSONObject() }
            val result = mutableMapOf<String, Entry>()
            val pending = ArrayDeque(listOf(""))
            val columns =
                arrayOf(
                    Document.COLUMN_DOCUMENT_ID,
                    Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE,
                    Document.COLUMN_SIZE,
                    Document.COLUMN_LAST_MODIFIED,
                )
            while (pending.isNotEmpty()) {
                val dir = pending.removeFirst()
                val children =
                    DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirs.getValue(dir))
                val cursor =
                    resolver.query(children, columns, null, null, null)
                        ?: throw IOException("The music folder could not be read")
                cursor.use {
                    while (it.moveToNext()) {
                        val id = it.getString(0)
                        val name = it.getString(1) ?: continue
                        names.getOrPut(dir) { mutableSetOf() }.add(name.lowercase())
                        if (name.startsWith(".")) continue
                        val path = if (dir.isEmpty()) name else "$dir/$name"
                        if (it.getString(2) == Document.MIME_TYPE_DIR) {
                            dirs[path] = id
                            pending.add(path)
                        } else if (SyncFiles.isSafePath(path)) {
                            val size = it.getLong(3)
                            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                            val key =
                                if (byContent) {
                                    val cacheKey = "$id|${it.getLong(4)}|$size"
                                    cache.optString(cacheKey).ifEmpty {
                                        fingerprint(uri, size).also { hash ->
                                            cache.put(cacheKey, hash)
                                        }
                                    }
                                } else {
                                    SyncFiles.pathKey(path, size)
                                }
                            result[path] = Entry(path, size, key, uri)
                        }
                    }
                }
            }
            if (byContent) runCatching { cacheFile.writeText(cache.toString()) }
            return result
        }

        /** SHA-256 of the size plus the first, middle and last 64 KB of a file. */
        private fun fingerprint(uri: Uri, size: Long): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(ByteBuffer.allocate(8).putLong(size).array())
            val block = 64 * 1024
            val descriptor =
                resolver.openFileDescriptor(uri, "r") ?: throw IOException("Could not read a file")
            descriptor.use {
                FileInputStream(it.fileDescriptor).channel.use { channel ->
                    val buffer = ByteBuffer.allocate(block)
                    val offsets =
                        if (size <= 3L * block) {
                            (0L until size step block.toLong()).toList()
                        } else {
                            listOf(0L, size / 2 - block / 2, size - block)
                        }
                    for (offset in offsets) {
                        buffer.clear()
                        while (buffer.hasRemaining()) {
                            if (channel.read(buffer, offset + buffer.position()) < 0) break
                        }
                        digest.update(buffer.array(), 0, buffer.position())
                    }
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun open(entry: Entry): InputStream =
            resolver.openInputStream(entry.uri) ?: throw IOException("Could not read a file")

        /**
         * Write a new file through a temporary name, so that a broken transfer never leaves a
         * half-written song behind. Existing files are never replaced.
         */
        fun create(path: String, size: Long, fill: (OutputStream) -> Long) {
            if (!SyncFiles.isSafePath(path)) throw IOException("Refused an unsafe file name")
            var dir = ""
            for (part in path.split('/').dropLast(1)) {
                val next = if (dir.isEmpty()) part else "$dir/$part"
                if (next !in dirs) {
                    val created = createDocument(dir, Document.MIME_TYPE_DIR, part)
                    dirs[next] = DocumentsContract.getDocumentId(created)
                }
                dir = next
            }

            val taken = names.getOrPut(dir) { mutableSetOf() }
            val original = path.substringAfterLast('/')
            val base = original.substringBeforeLast('.')
            val extension = original.substringAfterLast('.')
            var name = original
            var number = 2
            while (name.lowercase() in taken) name = "$base (${number++}).$extension"

            // A generic MIME type stops the provider from adding its own extension.
            val temp = createDocument(dir, "application/octet-stream", "$name.kiifi.tmp")
            var done = false
            try {
                val written =
                    resolver.openOutputStream(temp)?.use(fill)
                        ?: throw IOException("Could not write to the music folder")
                if (written != size) throw IOException("A file arrived incomplete")
                DocumentsContract.renameDocument(resolver, temp, name)
                    ?: throw IOException("Could not finish writing a file")
                done = true
            } finally {
                if (!done) runCatching { DocumentsContract.deleteDocument(resolver, temp) }
            }
            taken.add(name.lowercase())
            received.add(if (dir.isEmpty()) name else "$dir/$name")
        }

        private fun createDocument(dir: String, mime: String, name: String): Uri {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, dirs.getValue(dir))
            return DocumentsContract.createDocument(resolver, parent, mime, name)
                ?: throw IOException("Could not write to the music folder")
        }

        /** Tell Android about new files, so that the system music library sees them. */
        @Suppress("DEPRECATION")
        fun announce() {
            val id = DocumentsContract.getTreeDocumentId(tree)
            if (received.isEmpty() || !id.startsWith("primary:")) return
            val root = File(Environment.getExternalStorageDirectory(), id.substringAfter(':'))
            val paths = received.map { File(root, it).path }.toTypedArray()
            MediaScannerConnection.scanFile(context, paths, null, null)
        }
    }
}

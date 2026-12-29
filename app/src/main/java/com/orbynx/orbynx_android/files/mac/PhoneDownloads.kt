package com.orbynx.orbynx_android.files.mac

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.provider.MediaStore.Downloads
import androidx.core.content.edit
import com.google.protobuf.ByteString
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Saves downloads in the folder Download/Orbynx, where every file manager finds
 * them. It needs no permission: Android lets an app add files there. Until one
 * is finished, only Orbynx sees it.
 */
class PhoneDownloads(context: Context) : DownloadStorage {
    private val resolver: ContentResolver = context.contentResolver
    private val packageName = context.packageName
    /** What this process creates is still needed. */
    private val created: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override fun hasRoom(bytes: Long) = try {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes - RESERVE > bytes
    } catch (_: IllegalArgumentException) {
        // Then writing says whether it works.
        true
    }

    override fun create(name: String, folders: List<String>): DownloadFile {
        // Android finds the type from the name. A type that doesn't fit the name would change it.
        val values = ContentValues().apply {
            put(Downloads.DISPLAY_NAME, savedName(name))
            put(Downloads.RELATIVE_PATH, (listOf(FOLDER) + folders.take(MAX_FOLDERS).map(::savedName)).joinToString("/"))
            put(Downloads.IS_PENDING, 1)
        }
        val address = wrapped { resolver.insert(Downloads.EXTERNAL_CONTENT_URI, values) } ?: throw IOException("No place for the file")
        created += ContentUris.parseId(address)
        return Saved(address)
    }

    override fun discardLeftovers() {
        try {
            val query = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${Downloads.OWNER_PACKAGE_NAME} = ? AND ${Downloads.IS_PENDING} = 1")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(packageName))
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            }
            resolver.query(Downloads.EXTERNAL_CONTENT_URI, arrayOf(Downloads._ID), query, null)?.use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getLong(0)
                    if (id !in created) resolver.delete(ContentUris.withAppendedId(Downloads.EXTERNAL_CONTENT_URI, id), null, null)
                }
            }
        } catch (_: RuntimeException) {
            // Android deletes them by itself after a week.
        }
    }

    private inner class Saved(private val address: Uri) : DownloadFile {
        private var file: ParcelFileDescriptor? = null
        private var output: FileOutputStream? = null

        @Synchronized override fun write(content: ByteString, position: Long) {
            val output = output ?: open()
            output.channel.position(position)
            content.writeTo(output)
        }

        private fun open(): FileOutputStream {
            val opened = wrapped { resolver.openFileDescriptor(address, "rw") } ?: throw IOException("The file is gone")
            file = opened
            return FileOutputStream(opened.fileDescriptor).also { output = it }
        }

        @Synchronized override fun finish(size: Long): String {
            // An empty file was never opened.
            val output = output ?: open()
            // The file was longer before it changed on the Mac.
            output.channel.truncate(size)
            output.fd.sync()
            close()
            val changed = wrapped { resolver.update(address, ContentValues().apply { put(Downloads.IS_PENDING, 0) }, null, null) }
            if (changed != 1) throw IOException("The file is gone")
            return address.toString()
        }

        @Synchronized override fun discard() {
            try {
                close()
                resolver.delete(address, null, null)
            } catch (_: IOException) {
            } catch (_: RuntimeException) {
                // Somebody deleted it already.
            }
        }

        private fun close() {
            output = null
            file?.close()
            file = null
        }
    }

    /** The system's provider throws all kinds of exceptions, such as when the storage is gone. */
    private fun <T> wrapped(block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        throw IOException(e)
    }

    private companion object {
        val FOLDER = "${Environment.DIRECTORY_DOWNLOADS}/Orbynx"

        /** Deeper ones all go into the last one, so that a path never gets too long. */
        const val MAX_FOLDERS = 10

        /** A phone without any room stops working well. */
        const val RESERVE = 50_000_000L
    }
}

/** Kept in the app's preferences. Off at first: both users approved the link already. */
class SavedOfferChoice(context: Context) : MacOffers.Saved {
    private val preferences = context.getSharedPreferences("offers", Context.MODE_PRIVATE)

    override var asksFirst: Boolean
        get() = preferences.getBoolean("asks-first", false)
        set(value) = preferences.edit { putBoolean("asks-first", value) }
}

/**
 * [name] as a file here can be called. It comes from the network: no slashes,
 * nothing hidden, and not longer than a file system allows, with its ending.
 */
internal fun savedName(name: String): String {
    val clean = name.map { if (it in "/\\:*?\"<>|" || it.isISOControl() || it == '\uFFFD') '_' else it }.joinToString("").trim().let {
        if (it.startsWith('.')) "_" + it.drop(1) else it
    }.trimEnd('.', ' ').ifEmpty { "File" }
    if (clean.toByteArray().size <= MAX_NAME_BYTES) return clean
    val ending = clean.substringAfterLast('.', "").takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }?.let { ".$it" }.orEmpty()
    val short = StringBuilder()
    var bytes = ending.toByteArray().size
    for (character in clean.removeSuffix(ending).codePoints().toArray()) {
        val text = String(Character.toChars(character))
        bytes += text.toByteArray().size
        if (bytes > MAX_NAME_BYTES) break
        short.append(text)
    }
    return short.toString().trimEnd('.', ' ') + ending
}

/** 255 is the limit, and Android adds to a name that is taken, and while the file isn't finished. */
private const val MAX_NAME_BYTES = 180

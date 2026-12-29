package com.orbynx.orbynx_android.sending

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import com.orbynx.orbynx_android.communication.FileLimits
import com.orbynx.orbynx_android.files.FileContent
import com.orbynx.orbynx_android.files.FileVersion
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit

/**
 * Opens files that other apps drag or share. Only their `content` addresses:
 * with a path, another app could name one of Orbynx's own files, such as the
 * identity key, and Orbynx would send it.
 */
class SharedFiles(private val context: Context) : FileOpener {
    private val resolver: ContentResolver = context.contentResolver

    override fun open(address: String): TrayFile? {
        val uri = address.toUri()
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || isOwn(uri)) return null
        return try {
            val content = openDirectly(uri) ?: openCopy(uri) ?: return null
            try {
                val type = resolver.getType(uri)?.takeIf { it.length <= FileLimits.MAX_TYPE_LENGTH && '*' !in it }
                TrayFile(address, name(uri, type), content.version().size, type, content)
            } catch (e: Exception) {
                content.close()
                throw e
            }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            // The other app took the permission back, or failed itself.
            null
        }
    }

    private fun isOwn(uri: Uri): Boolean {
        // It can have a user in front, such as 10@media.
        val authority = uri.authority?.substringAfterLast('@') ?: return true
        return context.packageManager.resolveContentProvider(authority, 0)?.packageName == context.packageName
    }

    private fun name(uri: Uri, type: String?): String {
        val given = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        if (!given.isNullOrBlank()) return given
        val ending = type?.let(MimeTypeMap.getSingleton()::getExtensionFromMimeType)
        return if (ending == null) "File" else "File.$ending"
    }

    /** `null` if it isn't a real file, for example because it comes from a cloud while it is read. */
    private fun openDirectly(uri: Uri): FileContent? {
        val file = try {
            resolver.openFileDescriptor(uri, "r")
        } catch (_: IOException) {
            // Some apps give only a stream.
            null
        } ?: return null
        val isRegular = try {
            OsConstants.S_ISREG(Os.fstat(file.fileDescriptor).st_mode)
        } catch (_: ErrnoException) {
            false
        }
        if (isRegular) return Opened(file)
        file.close()
        return null
    }

    /** A Mac asks for any part of a file, so a stream has to be saved first. Nobody can find the copy, and it is gone once it is closed. */
    private fun openCopy(uri: Uri): FileContent? {
        val copy = File.createTempFile("outgoing", null, context.cacheDir)
        return try {
            (resolver.openInputStream(uri) ?: return null).use { from -> copy.outputStream().use { from.copyTo(it) } }
            Opened(ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY))
        } finally {
            copy.delete()
        }
    }

    private class Opened(private val file: ParcelFileDescriptor) : FileContent {
        private val channel = FileInputStream(file.fileDescriptor).channel

        override fun version(): FileVersion = try {
            val status = Os.fstat(file.fileDescriptor)
            val changed = TimeUnit.SECONDS.toNanos(status.st_mtim.tv_sec) + status.st_mtim.tv_nsec
            FileVersion(status.st_size, FileTime.from(changed, TimeUnit.NANOSECONDS))
        } catch (e: ErrnoException) {
            throw IOException(e)
        } catch (e: IllegalStateException) {
            // It was closed.
            throw IOException(e)
        }

        override fun read(bytes: ByteBuffer, position: Long) = channel.read(bytes, position)

        override fun close() {
            channel.close()
            file.close()
        }
    }
}

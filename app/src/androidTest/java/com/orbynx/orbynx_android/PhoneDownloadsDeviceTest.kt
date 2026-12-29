package com.orbynx.orbynx_android

import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.files.mac.DownloadFile
import com.orbynx.orbynx_android.files.mac.PhoneDownloads
import java.io.IOException
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Files from a Mac in the phone's real Download folder. */
@RunWith(AndroidJUnit4::class)
class PhoneDownloadsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val storage = PhoneDownloads(context)
    private val finished = mutableListOf<Uri>()

    @After fun cleanUp() {
        finished.forEach { context.contentResolver.delete(it, null, null) }
        afterARestart().discardLeftovers()
    }

    /** Another one didn't create the files, like after the app ended. */
    private fun afterARestart() = PhoneDownloads(context)

    private fun DownloadFile.write(bytes: ByteArray, position: Long = 0) = write(ByteString.copyFrom(bytes), position)
    private fun DownloadFile.end(size: Long) = Uri.parse(finish(size)).also { finished += it }
    private fun read(address: Uri) = context.contentResolver.openInputStream(address)!!.use { it.readBytes() }
    private fun column(address: Uri, name: String) = context.contentResolver.query(address, arrayOf(name), null, null, null)!!.use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    @Test fun aFileArrivesInParts() {
        val content = Random(1).nextBytes(300_000)
        val file = storage.create("Orbynx test.pdf")
        file.write(content.copyOfRange(0, 100_000))
        file.write(content.copyOfRange(100_000, 300_000), 100_000)
        val address = file.end(300_000)
        assertArrayEquals(content, read(address))
        assertEquals("${Environment.DIRECTORY_DOWNLOADS}/Orbynx/", column(address, MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("application/pdf", column(address, MediaStore.MediaColumns.MIME_TYPE))
        assertEquals("0", column(address, MediaStore.MediaColumns.IS_PENDING))
    }

    @Test fun aFileThatBecameShorterHasNoOldEnd() {
        val file = storage.create("Orbynx test.txt")
        file.write(ByteArray(1_000) { 1 })
        file.write(ByteArray(10) { 2 })
        assertArrayEquals(ByteArray(10) { 2 }, read(file.end(10)))
    }

    @Test fun anEmptyFileIsAFile() = assertEquals(0, read(storage.create("Orbynx empty").end(0)).size)

    @Test fun foldersStayInTheFolder() {
        val address = storage.create("a.txt", listOf("Orbynx test", "..", "b/c")).run { write(byteArrayOf(1)); end(1) }
        assertEquals("${Environment.DIRECTORY_DOWNLOADS}/Orbynx/Orbynx test/_/b_c/", column(address, MediaStore.MediaColumns.RELATIVE_PATH))
        val deep = storage.create("a.txt", List(50) { "Orbynx deep" }).run { write(byteArrayOf(1)); end(1) }
        assertEquals(12, column(deep, MediaStore.MediaColumns.RELATIVE_PATH)!!.trim('/').split('/').size)
    }

    @Test fun aNameThatIsTakenReplacesNothing() {
        val first = storage.create("Orbynx same.txt").run { write(byteArrayOf(1)); end(1) }
        val second = storage.create("Orbynx same.txt").run { write(byteArrayOf(2)); end(1) }
        assertNotEquals(column(first, MediaStore.MediaColumns.DISPLAY_NAME), column(second, MediaStore.MediaColumns.DISPLAY_NAME))
        assertArrayEquals(byteArrayOf(1), read(first))
    }

    @Test fun whatIsDiscardedIsGone() {
        val file = storage.create("Orbynx gone.txt")
        file.write(byteArrayOf(1))
        file.discard()
        file.discard()
        assertThrows(IOException::class.java) { file.finish(1) }
    }

    @Test fun onlyUnfinishedFilesAreLeftovers() {
        val done = storage.create("Orbynx done.txt").run { write(byteArrayOf(1)); end(1) }
        val left = storage.create("Orbynx left.txt")
        left.write(byteArrayOf(1))
        storage.discardLeftovers()
        left.write(byteArrayOf(2)) // It is still needed.
        afterARestart().discardLeftovers()
        assertArrayEquals(byteArrayOf(1), read(done))
        assertThrows(IOException::class.java) { left.finish(1) }
        assertNull(column(done, MediaStore.MediaColumns.DISPLAY_NAME).takeIf { it != "Orbynx done.txt" })
    }
}

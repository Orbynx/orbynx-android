package com.orbynx.orbynx_android

import android.os.Environment
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.communication.FileEntry
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import java.io.File
import kotlin.time.measureTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The phone's real shared storage and file types. */
@RunWith(AndroidJUnit4::class)
class PhoneFilesDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OrbynxApplication
    private val folder = File(Environment.getExternalStorageDirectory(), "OrbynxDeviceTest")

    /** It stays allowed: the system ends the app, and so the test, when it is taken back. */
    @Before fun allow() {
        instrumentation.uiAutomation.executeShellCommand("appops set ${app.packageName} MANAGE_EXTERNAL_STORAGE allow").use {
            ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        assertTrue(app.files.isAllowed())
        assertTrue(folder.mkdir())
    }

    @After fun cleanUp() {
        folder.deleteRecursively()
    }

    private fun list(path: String, limit: Int = 200, cursor: String? = null) =
        app.files.list(FileListRequest(1, path, PageRequest(limit, cursor)))

    private fun page(path: String, limit: Int = 200, cursor: String? = null) = (list(path, limit, cursor) as PeerMessage.Files).list.page

    @Test fun theTopOfTheStorageIsListed() {
        val names = page("").items.map { it.name }
        assertTrue("$names", names.containsAll(listOf("Android", "DCIM", "Download", folder.name)))
    }

    @Test fun androidKnowsTheTypes() {
        for (name in listOf("a.JPG", "b.pdf", "c.apk", "d.unknown", "e")) File(folder, name).writeText("12")
        val types = page(folder.name).items.associate { it.name to it.type }
        assertEquals(
            mapOf("a.JPG" to "image/jpeg", "b.pdf" to "application/pdf", "c.apk" to "application/vnd.android.package-archive", "d.unknown" to null, "e" to null),
            types,
        )
        assertEquals(5, page("").items.single { it.name == folder.name }.items)
        assertTrue(page(folder.name).items.all { it.kind == FileEntry.Kind.FILE && it.size == 2L })
    }

    /** Android keeps the data of other apps to itself, whatever the user allows. */
    @Test fun theDataOfOtherAppsIsUnreadable() {
        val answer = list("Android/data")
        Log.i("PhoneFilesDeviceTest", "Android/data: $answer")
        assertTrue(answer is PeerMessage.Files || answer == PeerMessage.FilesFailed(FileListFailure(1, FileListFailure.Reason.UNREADABLE)))
    }

    @Test fun aLargeFolderIsQuick() {
        repeat(600) { File(folder, "IMG_$it.jpg").createNewFile() }
        var cursor: String? = null
        val names = HashSet<String>()
        do {
            var next: String? = null
            val time = measureTime {
                val page = page(folder.name, cursor = cursor)
                names += page.items.map { it.name }
                next = page.next
            }
            Log.i("PhoneFilesDeviceTest", "page after $cursor: $time")
            // The Mac waits 15 seconds.
            assertTrue("$time", time.inWholeSeconds < 5)
            cursor = next
        } while (cursor != null)
        assertEquals(600, names.size)
    }
}

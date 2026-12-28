package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.ComputerState
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.copy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputerStateTest {
    @Test fun aStateMustMakeSense() {
        assertTrue(COMPUTER.isValid)
        assertTrue(ComputerState.getDefaultInstance().isValid)
        val wrong = listOf<ComputerState>(
            COMPUTER.copy { battery = battery.copy { level = 101 } }, COMPUTER.copy { battery = battery.copy { level = -1 } },
            COMPUTER.copy { storageFree = storageSize + 1 }, COMPUTER.copy { storageFree = -1 }, COMPUTER.copy { storageSize = -1 },
            COMPUTER.copy { memoryUsed = memorySize + 1 }, COMPUTER.copy { processorLoad = 101 }, COMPUTER.copy { processorLoad = -1 },
            COMPUTER.copy { uptime = -1 }, COMPUTER.copy { processor = "a".repeat(101) }, COMPUTER.copy { product = "a\nb" },
        )
        for (state in wrong) assertFalse("$state", state.isValid)
    }

    private fun file(name: String) = fileEntry(name, FileEntry.Kind.KIND_FILE, 1, 2)

    @Test fun entriesOfAMacFollowTheContract() {
        for (name in listOf("a", "ä b.txt", "a".repeat(765), "a\u202Eb")) assertTrue(name, file(name).isValid)
        for (name in listOf("", ".", "..", "a/b", "/", "a\u0000", "a".repeat(766))) assertFalse(name, file(name).isValid)
        assertFalse(fileEntry("a", FileEntry.Kind.KIND_UNSPECIFIED, 1).isValid)
        assertFalse(fileEntry("a", FileEntry.Kind.KIND_FILE, -1).isValid)
        assertFalse(fileEntry("a", FileEntry.Kind.KIND_FILE, 1, -1).isValid)
        assertFalse(fileEntry("a", FileEntry.Kind.KIND_FOLDER, 1, items = -1).isValid)
        assertFalse(fileEntry("a", FileEntry.Kind.KIND_FILE, 1, type = "a".repeat(256)).isValid)
    }

    @Test fun aPageMustMakeSense() {
        val page = Page(listOf(file("a")), "fa", 2)
        assertEquals(page, fileList(1, page).pageOrNull())
        assertEquals(Page<FileEntry>(emptyList(), null, 0), fileList(1, Page(emptyList(), null, 0)).pageOrNull())
        assertNull("it could go on forever", fileList(1, Page(emptyList(), "x", 3)).pageOrNull())
        assertNull(fileList(1, Page(listOf(file("a")), null, 0)).pageOrNull())
        assertNull(fileList(1, Page(List(201) { file("$it") }, null, 201)).pageOrNull())
        assertNull(fileList(1, Page(listOf(file("..")), null, 1)).pageOrNull())
    }

    @Test fun aNameCannotPretendToBeAnother() {
        assertEquals("photo\uFFFDgpj.exe", displayName("photo\u202Egpj.exe"))
        assertEquals("a\uFFFDb", displayName("a\nb"))
        assertEquals("Ü 👩‍💻.txt", displayName("Ü 👩‍💻.txt"))
    }
}

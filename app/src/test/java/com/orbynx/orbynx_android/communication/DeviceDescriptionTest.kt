package com.orbynx.orbynx_android.communication

import com.orbynx.orbynx_android.devices.ThisPhone.Companion.printable
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.copy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the shared contract for what a device says about itself. */
class DeviceDescriptionTest {
    private val mac = deviceDescription("mac-1", "Ana’s Mac", "Mac16,12", "macOS 26.7", DeviceDescription.Kind.KIND_COMPUTER)

    @Test fun acceptsValidDetails() {
        val valid = listOf(
            mac, mac.copy { id = "a" }, mac.copy { id = "aZ0-_." + "x".repeat(122) }, mac.copy { name = " x " },
            mac.copy { name = "x".repeat(100) }, mac.copy { name = "💻".repeat(100) },
        )
        for (device in valid) assertTrue("$device", device.isValid(DeviceDescription.Kind.KIND_COMPUTER))
        assertFalse(mac.isValid(DeviceDescription.Kind.KIND_PHONE))
        assertFalse(mac.copy { clearKind() }.isValid(DeviceDescription.Kind.KIND_COMPUTER))
    }

    @Test fun refusesInvalidDetails() {
        for (id in listOf("", "a b", "é", "a\n", "x".repeat(129))) assertFalse(id, mac.copy { this.id = id }.isValid(DeviceDescription.Kind.KIND_COMPUTER))
        for (text in listOf("", " \u00A0", "a\nb", "a\u0000b", "a\u202Eb", "a\u200Bb", "x".repeat(101), "💻".repeat(101))) {
            assertFalse(text, mac.copy { name = text }.isValid(DeviceDescription.Kind.KIND_COMPUTER))
            assertFalse(text, mac.copy { model = text }.isValid(DeviceDescription.Kind.KIND_COMPUTER))
            assertFalse(text, mac.copy { os = text }.isValid(DeviceDescription.Kind.KIND_COMPUTER))
        }
    }

    /** The Mac refuses a name that breaks its rules, so never send one. */
    @Test fun thisPhoneSendsAValidName() {
        val names = mapOf(
            null to "Pixel", "" to "Pixel", " \n " to "Pixel", "\u200B" to "Pixel",
            "Ana’s phone 📱" to "Ana’s phone 📱", "a\u0007b\u202Ec\n" to "abc",
            "x".repeat(150) to "x".repeat(100), "📱".repeat(150) to "📱".repeat(100),
        )
        for ((given, expected) in names) {
            assertEquals(expected, printable(given, "Pixel"))
            assertTrue(mac.copy { name = expected }.isValid(DeviceDescription.Kind.KIND_COMPUTER))
        }
    }
}

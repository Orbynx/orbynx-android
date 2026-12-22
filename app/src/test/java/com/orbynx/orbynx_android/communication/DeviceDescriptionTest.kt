package com.orbynx.orbynx_android.communication

import com.orbynx.orbynx_android.devices.ThisPhone.Companion.printable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the shared contract for what a device says about itself. */
class DeviceDescriptionTest {
    private val mac = DeviceDescription("mac-1", "Ana’s Mac", "Mac16,12", "macOS 26.7", "computer")

    @Test fun acceptsValidDetails() {
        val valid = listOf(
            mac, mac.copy(id = "a"), mac.copy(id = "aZ0-_." + "x".repeat(122)), mac.copy(name = " x "),
            mac.copy(name = "x".repeat(100)), mac.copy(name = "💻".repeat(100)),
        )
        for (device in valid) assertTrue("$device", device.isValid("computer"))
        assertFalse(mac.isValid("phone"))
    }

    @Test fun refusesInvalidDetails() {
        for (id in listOf("", "a b", "é", "a\n", "x".repeat(129))) assertFalse(id, mac.copy(id = id).isValid("computer"))
        for (text in listOf("", " \u00A0", "a\nb", "a\u0000b", "a\u202Eb", "a\u200Bb", "x".repeat(101), "💻".repeat(101))) {
            assertFalse(text, mac.copy(name = text).isValid("computer"))
            assertFalse(text, mac.copy(model = text).isValid("computer"))
            assertFalse(text, mac.copy(os = text).isValid("computer"))
        }
    }

    /** The Mac refuses a name that breaks its rules, so never send one. */
    @Test fun thisPhoneSendsAValidName() {
        val names = mapOf(
            null to "Pixel", "" to "Pixel", " \n " to "Pixel", "\u200B" to "Pixel",
            "Ana’s phone 📱" to "Ana’s phone 📱", "a\u0007b\u202Ec\n" to "abc",
            "x".repeat(150) to "x".repeat(100), "📱".repeat(150) to "📱".repeat(100),
        )
        for ((name, expected) in names) {
            assertEquals(expected, printable(name, "Pixel"))
            assertTrue(mac.copy(name = expected).isValid("computer"))
        }
    }
}

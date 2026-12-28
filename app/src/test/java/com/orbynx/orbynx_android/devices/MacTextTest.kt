package com.orbynx.orbynx_android.devices

import com.orbynx.orbynx_android.communication.COMPUTER
import com.orbynx.orbynx_android.communication.batteryStatus
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.protocol.BatteryStatus.Source
import com.orbynx.protocol.BatteryStatus.State
import com.orbynx.protocol.ComputerState
import com.orbynx.protocol.copy
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MacTextTest {
    private fun mac(name: String, model: String) = TrustedMac("1", name, model, "macOS 27.2", ByteArray(32), "00", 0)

    @Test fun sizesReadLikeOnTheMac() {
        val sizes = mapOf(
            0L to "0 B", 999L to "999 B", 1_000L to "1 KB", 3_400L to "3.4 KB", 999_960L to "1 MB", 38_400_000L to "38.4 MB", 412_316_860_416L to "412 GB",
            994_662_584_320L to "995 GB", 999_990_000_000L to "1 TB", 2_500_000_000_000L to "2.5 TB",
        )
        for ((bytes, text) in sizes) assertEquals(text, fileSize(bytes, Locale.US))
        assertEquals("36 GB", memorySize(38_654_705_664, Locale.US))
        assertEquals("20 GB", memorySize(21_474_836_480, Locale.US))
        assertEquals("3,4 KB", fileSize(3_400, Locale.GERMANY))
    }

    @Test fun durations() {
        val times = mapOf(59L to "0 min", 720L to "12 min", 3_600L to "1 h", 11_520L to "3 h 12 min", 86_400L to "1 d", 356_400L to "4 d 3 h")
        for ((seconds, text) in times) assertEquals(text, duration(seconds))
    }

    @Test fun batteryWords() {
        assertEquals("Charging", batteryStatus(50, State.STATE_CHARGING, Source.SOURCE_AC).words)
        assertEquals("Plugged in", batteryStatus(80, State.STATE_NOT_CHARGING, Source.SOURCE_AC).words)
        assertEquals("On battery", batteryStatus(21, State.STATE_DISCHARGING).words)
        assertEquals("Low, on battery", batteryStatus(20, State.STATE_DISCHARGING).words)
        assertFalse(batteryStatus(5, State.STATE_CHARGING, Source.SOURCE_USB).isLow)
    }

    @Test fun aMacIsDrawnAsWhatItIs() {
        val state = COMPUTER
        assertTrue(isPortable(mac("a", "Mac16,12"), null))
        assertTrue(isPortable(mac("a", "Mac16,12"), state))
        assertFalse(isPortable(mac("a", "Mac16,12"), state.copy { product = "Mac mini (2024)"; clearBattery() }))
        assertFalse(isPortable(mac("a", "Mac16,12"), state.copy { product = ""; clearBattery() }))
        assertTrue("it says nothing", isPortable(mac("a", "Mac16,12"), ComputerState.getDefaultInstance()))
        assertEquals("Mac16,12", productName(mac("a", "Mac16,12"), ComputerState.getDefaultInstance()))
        assertEquals("MacBook Pro (14-inch, 2024)", productName(mac("a", "Mac16,12"), state))
    }

    @Test fun fullStorage() {
        assertFalse(COMPUTER.isAlmostFull)
        assertTrue(COMPUTER.copy { storageFree = storageSize / 11 }.isAlmostFull)
        assertFalse("unknown", ComputerState.getDefaultInstance().isAlmostFull)
        assertEquals(0f, fraction(1, 0))
        assertEquals(0.5f, fraction(1, 2))
    }
}

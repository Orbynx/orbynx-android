package com.orbynx.orbynx_android.devices.monitoring

import android.os.BatteryManager
import com.orbynx.orbynx_android.communication.BatteryStatus
import com.orbynx.orbynx_android.communication.BatteryStatus.Source
import com.orbynx.orbynx_android.communication.BatteryStatus.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneBatteryTest {
    @Test fun readsWhatTheSystemReports() {
        assertEquals(
            BatteryStatus(82, State.CHARGING, Source.USB),
            batteryStatus(82, 100, BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_PLUGGED_USB),
        )
        assertEquals(BatteryStatus(50, State.DISCHARGING), batteryStatus(127, 254, BatteryManager.BATTERY_STATUS_DISCHARGING, 0))
        assertEquals(
            BatteryStatus(100, State.FULL, Source.AC),
            batteryStatus(100, 100, BatteryManager.BATTERY_STATUS_FULL, BatteryManager.BATTERY_PLUGGED_AC),
        )
        assertEquals(BatteryStatus(0, State.UNKNOWN), batteryStatus(0, 100, 99, 99))
    }

    @Test fun anUnknownLevelIsNotReported() {
        for ((level, scale) in listOf(-1 to 100, 50 to -1, 50 to 0, 101 to 100)) {
            assertNull("$level of $scale", batteryStatus(level, scale, BatteryManager.BATTERY_STATUS_FULL, 0))
        }
    }
}

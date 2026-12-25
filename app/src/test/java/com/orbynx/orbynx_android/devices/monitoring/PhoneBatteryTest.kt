package com.orbynx.orbynx_android.devices.monitoring

import android.os.BatteryManager
import com.orbynx.orbynx_android.communication.batteryStatus
import com.orbynx.protocol.BatteryStatus.Source
import com.orbynx.protocol.BatteryStatus.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneBatteryTest {
    @Test fun readsWhatTheSystemReports() {
        assertEquals(
            batteryStatus(82, State.STATE_CHARGING, Source.SOURCE_USB),
            batteryStatus(82, 100, BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_PLUGGED_USB),
        )
        assertEquals(batteryStatus(50, State.STATE_DISCHARGING), batteryStatus(127, 254, BatteryManager.BATTERY_STATUS_DISCHARGING, 0))
        assertEquals(
            batteryStatus(100, State.STATE_FULL, Source.SOURCE_AC),
            batteryStatus(100, 100, BatteryManager.BATTERY_STATUS_FULL, BatteryManager.BATTERY_PLUGGED_AC),
        )
        assertEquals(batteryStatus(0, State.STATE_UNSPECIFIED), batteryStatus(0, 100, 99, 99))
    }

    @Test fun anUnknownLevelIsNotReported() {
        for ((level, scale) in listOf(-1 to 100, 50 to -1, 50 to 0, 101 to 100)) {
            assertNull("$level of $scale", batteryStatus(level, scale, BatteryManager.BATTERY_STATUS_FULL, 0))
        }
    }
}

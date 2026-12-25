package com.orbynx.orbynx_android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.communication.ScreenTimeLimits
import com.orbynx.orbynx_android.devices.monitoring.PhoneScreenTime
import com.orbynx.orbynx_android.devices.monitoring.batteryStatus
import com.orbynx.protocol.ScreenTime
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the system really says about the battery and the apps that were used. */
@RunWith(AndroidJUnit4::class)
class PhoneReportsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val screenTime = PhoneScreenTime(context)
    private val wasAllowed = screenTime.isAllowed()

    private fun allow(isAllowed: Boolean) {
        val mode = if (isAllowed) "allow" else "default"
        instrumentation.uiAutomation.executeShellCommand("appops set ${context.packageName} GET_USAGE_STATS $mode").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }

    @After fun restore() = allow(wasAllowed)

    @Test fun theBatteryIsKnownAtOnce() = runBlocking {
        val status = withTimeout(5_000) { context.batteryStatus().first() }
        assertTrue("$status", status.level in 0..100)
    }

    @Test fun withoutAccessThereIsNoScreenTime() {
        allow(false)
        assertFalse(screenTime.isAllowed())
        assertEquals(ScreenTime.getDefaultInstance(), screenTime.read())
    }

    @Test fun withAccessTheWeekFollowsTheContract() {
        allow(true)
        val report = screenTime.read()
        assertTrue(report.access)
        assertEquals(ScreenTimeLimits.DAYS, report.daysCount)
        assertEquals(LocalDate.now().toString(), report.daysList.last().date)
        for (day in report.daysList) {
            assertEquals(24, day.hoursCount)
            assertTrue(day.hoursList.all { it in 0..7_200 })
            assertTrue(day.appsCount <= ScreenTimeLimits.MAX_APPS)
            for (app in day.appsList) {
                assertTrue(app.id, app.name.codePointCount(0, app.name.length) in 1..ScreenTimeLimits.MAX_NAME_LENGTH)
                assertTrue(app.id, app.seconds in 1..day.seconds)
            }
        }
    }

    @Test fun allowingItIsNoticed() = runBlocking {
        allow(false)
        var isFirst = true
        val report = withTimeout(10_000) {
            screenTime.reports().first {
                if (isFirst) allow(true)
                isFirst = false
                it.access
            }
        }
        assertEquals(ScreenTimeLimits.DAYS, report.daysCount)
    }
}

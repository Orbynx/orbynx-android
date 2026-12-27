package com.orbynx.orbynx_android

import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.background.UnlockedService
import com.orbynx.orbynx_android.communication.touch
import com.orbynx.orbynx_android.control.StayUnlocked
import com.orbynx.orbynx_android.control.isUnlocked
import com.orbynx.orbynx_android.devices.monitoring.batteryStatus
import com.orbynx.orbynx_android.mirroring.PixelSize
import com.orbynx.protocol.BatteryStatus.Source
import com.orbynx.protocol.TouchScreen.Phase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real window, with the real battery, screen and lock. */
@RunWith(AndroidJUnit4::class)
class StayUnlockedDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OrbynxApplication
    private val power = app.getSystemService(PowerManager::class.java)

    private fun shell(command: String) = FakeChat.shell(command).trim()

    private suspend fun wait(what: String, millis: Long = 10_000, isDone: () -> Boolean) = withTimeoutOrNull(millis) {
        while (!isDone()) delay(100)
        true
    }.let { if (it == null) throw AssertionError(what) }

    private fun window() = shell("dumpsys window windows").substringAfter("Orbynx keeps the screen on", "").substringBefore("Window #")
    /** Whether the window has turned down the light. */
    private fun isDark() = "sbrt=0.01" in window()

    @Test fun thePhoneStaysOnWhileItCharges(): Unit = runBlocking {
        val timeout = shell("settings get system screen_off_timeout")
        val stayOn = shell("settings get global stay_on_while_plugged_in")
        val stayUnlocked = StayUnlocked(
            object : StayUnlocked.Saved { override var isOn = false },
            app.batteryStatus().map { it.source != Source.SOURCE_UNSPECIFIED }, app.isUnlocked(),
        )
        val service = launch(Dispatchers.Default) { UnlockedService(stayUnlocked, app.control).run() }
        val control = launch(Dispatchers.Default) { app.control.run() }
        try {
            shell("dumpsys battery set ac 1")
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            FakeChat.allowControl(app, true)
            wait("the control") { app.control.isAllowedNow }
            delay(500)
            assertTrue("it is off", window().isEmpty())

            stayUnlocked.turn(true)
            // Soon after the phone started, Android tells only late that it was unlocked.
            wait("the window", 30_000) { window().isNotEmpty() }
            // Only now: the phone would lock before, and nothing may unlock it.
            shell("settings put system screen_off_timeout 8000")
            shell("settings put global stay_on_while_plugged_in 0") // It would keep the screen on by itself.
            delay(20_000)
            assertTrue("longer than Android's own time", power.isInteractive)
            assertTrue("still bright", !isDark())
            wait("dark", 15_000) { isDark() }
            assertTrue(power.isInteractive)

            // A Mac's finger, then the phone's user.
            val video = PixelSize(100, 200)
            app.control.handle(touch(1, Phase.PHASE_DOWN, 50, 60, 0, 100, 200), video)
            app.control.handle(touch(1, Phase.PHASE_UP, 50, 60, 50, 100, 200), video)
            delay(2_000)
            assertTrue("a Mac leaves it dark", isDark())
            shell("input tap 500 700")
            wait("bright again") { !isDark() }

            // The power button still works.
            shell("input keyevent KEYCODE_SLEEP")
            wait("off") { !power.isInteractive && window().isEmpty() }
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            wait("the window again") { window().isNotEmpty() }

            shell("dumpsys battery set ac 0")
            shell("dumpsys battery set usb 0")
            wait("unplugged") { window().isEmpty() }
            wait("the screen turns off", 20_000) { !power.isInteractive }
        } finally {
            service.cancelAndJoin()
            control.cancelAndJoin()
            FakeChat.allowControl(app, false)
            shell("dumpsys battery reset")
            shell("settings put system screen_off_timeout $timeout")
            shell("settings put global stay_on_while_plugged_in $stayOn")
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            shell("input keyevent KEYCODE_HOME")
        }
    }
}

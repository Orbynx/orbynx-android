package com.orbynx.orbynx_android

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.sending.EdgePanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real window over the home screen. Only drawing it shows whether its content works. */
@RunWith(AndroidJUnit4::class)
class EdgePanelDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OrbynxApplication

    private fun shell(command: String) = FakeChat.shell(command)

    private fun isShown() = "Orbynx panel" in shell("dumpsys window windows")

    /** The colors around a point, so that two pictures of the screen can be compared. */
    private fun colors(x: Int, y: Int): List<Int> {
        val screen = FakeChat.automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        return (-60..60 step 10).flatMap { dy -> (0..EDGE step 2).map { dx -> screen.getPixel(if (x > screen.width / 2) x - dx else x + dx, y + dy) } }
    }

    private suspend fun wait(what: String, isDone: () -> Boolean) = assertTrue(what, withTimeoutOrNull(10_000) {
        while (!isDone()) delay(100)
        true
    } == true)

    @Test fun theHandleIsDrawnAndOpensTheTray(): Unit = runBlocking {
        val access = shell("appops get ${app.packageName} SYSTEM_ALERT_WINDOW")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        shell("input keyevent KEYCODE_HOME")
        shell("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        wait("the permission") { app.panelChoice.isAllowed() }
        // The home screen comes in with an animation.
        delay(1_500)
        val (width, height) = FakeChat.automation.takeScreenshot().let { it.width to it.height }
        val place = app.panelChoice.place
        val x = if (place.isRight) width - 1 - EDGE else EDGE
        val inTray = if (place.isRight) width * 3 / 4 else width / 4
        val y = (place.height * height).toInt()
        val edgeBefore = colors(x, y)
        val trayBefore = colors(inTray, y)
        val panel = launch(Dispatchers.Default) { EdgePanel(app, app.tray, app.themes.palette, app.panelChoice).show() }
        try {
            wait("the window") { isShown() }
            // Several frames.
            delay(1_000)
            assertTrue("it is still there", panel.isActive && isShown())
            assertNotEquals("the handle is drawn", edgeBefore, colors(x, y))
            assertEquals("and nothing else", trayBefore, colors(inTray, y))
            shell("input tap $x $y")
            delay(1_000)
            assertTrue(panel.isActive && isShown())
            assertNotEquals("the tray is drawn", trayBefore, colors(inTray, y))
        } finally {
            panel.cancelAndJoin()
            shell("appops set ${app.packageName} SYSTEM_ALERT_WINDOW ${if ("allow" in access) "allow" else "default"}")
        }
        wait("it is gone") { !isShown() }
    }

    private companion object {
        const val EDGE = 8
    }
}

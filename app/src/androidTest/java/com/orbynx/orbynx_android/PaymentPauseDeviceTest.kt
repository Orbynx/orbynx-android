package com.orbynx.orbynx_android

import android.content.ComponentName
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.clipboard.ClipboardWatchService
import com.orbynx.orbynx_android.control.PhoneControlService
import com.orbynx.orbynx_android.settings.PaymentPause.State
import com.orbynx.orbynx_android.settings.SavedPaymentPause
import com.orbynx.orbynx_android.settings.SharedFeature
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The real switches in the accessibility settings. */
@RunWith(AndroidJUnit4::class)
class PaymentPauseDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OrbynxApplication
    private val services = listOf(PhoneControlService::class.java, ClipboardWatchService::class.java)
        .joinToString(":") { ComponentName(app, it).flattenToString() }

    private fun enabled() = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    private fun allow() = FakeChat.shell("settings put secure enabled_accessibility_services $services")

    private suspend fun waitFor(state: State) = withTimeout(10_000) { app.paymentPause.state.first { it == state } }
    private suspend fun waitForBoth() = withTimeout(10_000) {
        app.control.isAllowed.first { it }
        app.clipboard.isAllowed.first { it }
    }

    @Test fun itTurnsOffBothSwitches(): Unit = runBlocking {
        val both = setOf(SharedFeature.Control, SharedFeature.Clipboard)
        val before = enabled()
        try {
            allow()
            waitForBoth()
            app.paymentPause.pause()
            waitFor(State.Paused)
            assertEquals("other apps ask the system for this list", "", enabled())
            assertEquals(both, app.paymentPause.paused.value)
            assertEquals("it is kept", both, SavedPaymentPause(app).paused)

            allow()
            waitForBoth()
            withTimeout(10_000) { app.paymentPause.paused.first { it.isEmpty() } }
            waitFor(State.CanPause)
        } finally {
            if (before.isEmpty()) FakeChat.allowControl(app, false) else FakeChat.shell("settings put secure enabled_accessibility_services $before")
            app.paymentPause.forget()
        }
    }
}

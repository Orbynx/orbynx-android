package com.orbynx.orbynx_android

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.notificationPostedOrNull

/** Controls the [FakeChatApp] and "Notification access" from a test. */
object FakeChat {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** The app that posts, not Orbynx. */
    val packageName: String = instrumentation.context.packageName

    fun prepare() = instrumentation.uiAutomation.grantRuntimePermission(packageName, Manifest.permission.POST_NOTIFICATIONS)

    fun send(action: String, text: String? = null, kind: String? = null) = instrumentation.targetContext.sendBroadcast(
        Intent(action).setComponent(ComponentName(packageName, FakeChatApp::class.java.name))
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(FakeChatApp.TEXT, text).apply { if (kind != null) putExtra(FakeChatApp.KIND, kind) },
    )

    fun allowListener(context: Context, isAllowed: Boolean) {
        val command = if (isAllowed) "allow_listener" else "disallow_listener"
        val component = PhoneNotificationListener.component(context).flattenToString()
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd notification $command $component"))
            .use { it.readBytes() }
    }

    /** The notification of the fake app in [message], or `null`: the phone has others too. */
    fun notificationIn(message: PeerMessage) =
        message.notificationPostedOrNull?.takeIf { it.app.id == packageName }
}

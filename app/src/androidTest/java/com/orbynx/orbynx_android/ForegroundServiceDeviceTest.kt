package com.orbynx.orbynx_android

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.background.ForegroundService
import com.orbynx.orbynx_android.communication.NOT_LINKED
import com.orbynx.orbynx_android.communication.PING
import com.orbynx.orbynx_android.communication.PONG
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.communication.deviceDescription
import com.orbynx.orbynx_android.communication.dismissNotifications
import com.orbynx.orbynx_android.communication.fileDownloadFailure
import com.orbynx.orbynx_android.communication.fileDownloadRequest
import com.orbynx.orbynx_android.communication.fileEnded
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.fileListRequest
import com.orbynx.orbynx_android.communication.imageRequest
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.orbynx_android.communication.pressNotification
import com.orbynx.orbynx_android.communication.subscribed
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.PhoneNotification
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.peerMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real foreground service of the app, with no screen open. The test plays a Mac that
 * finds the phone with mDNS. It needs a phone without linked Macs, because it
 * uses the app's own database.
 */
@RunWith(AndroidJUnit4::class)
class ForegroundServiceDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OrbynxApplication
    private val mac = deviceDescription("foreground-service-test", "Test Mac", "Mac15,3", "macOS 27.2", DeviceDescription.Kind.KIND_COMPUTER)

    @Suppress("DEPRECATION") // It still lists the app's own services.
    private fun foregroundServices() = app.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE).filter { it.foreground }.map { it.service.shortClassName }.toSet()

    private fun notificationTitles() = app.getSystemService(NotificationManager::class.java)
        .activeNotifications.map { it.notification.extras.getString(Notification.EXTRA_TITLE) }

    private suspend fun waitUntil(condition: () -> Boolean) {
        while (!condition()) delay(50)
    }

    private suspend fun findPort(name: String): Int {
        val nsd = app.getSystemService(NsdManager::class.java)
        val port = CompletableDeferred<Int>()
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
            override fun onServiceUpdated(info: NsdServiceInfo) { port.complete(info.port) }
            override fun onServiceLost() = Unit
            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        val service = NsdServiceInfo().apply {
            serviceName = name
            serviceType = PhoneAnnouncer.SERVICE_TYPE
        }
        val executor = Executors.newSingleThreadExecutor()
        nsd.registerServiceInfoCallback(service, executor, callback)
        return try {
            port.await()
        } finally {
            nsd.unregisterServiceInfoCallback(callback)
        }
    }

    /** With the app closed and a real file of 20 MB, if the test may write one. */
    private suspend fun download(channel: SecureChannel) {
        val file = File(Environment.getExternalStorageDirectory(), "OrbynxTransferTest.bin")
        if (!app.files.isAllowed()) {
            channel.send(peerMessage { downloadFile = fileDownloadRequest(1, file.name) })
            assertEquals(peerMessage { downloadFailed = fileDownloadFailure(1, FileDownloadFailure.Reason.REASON_NO_ACCESS) }, channel.receive(5_000))
            return
        }
        val content = Random(1).nextBytes(20_000_000)
        file.writeBytes(content)
        try {
            channel.send(peerMessage { downloadFile = fileDownloadRequest(1, file.name) })
            assertEquals(content.size.toLong(), channel.receive(5_000).fileStart.size)
            val received = ByteArrayOutputStream(content.size)
            var wasAwake = false
            while (true) {
                val message = channel.receive(5_000)
                if (message == fileEnded(1)) break
                assertTrue("${message.contentCase}", message.hasFileData())
                message.fileData.content.writeTo(received)
                if (!wasAwake) wasAwake = holdsWakeLock()
            }
            assertTrue(content.contentEquals(received.toByteArray()))
            assertTrue("the phone must not fall asleep", wasAwake)
            waitUntil { !holdsWakeLock() }
        } finally {
            file.delete()
        }
    }

    /** With the app closed: reads a real notification of another app, replies to it and clears it. */
    private suspend fun useNotifications(channel: SecureChannel) {
        FakeChat.prepare()
        FakeChat.send(FakeChatApp.CANCEL)
        FakeChat.allowListener(app, true)
        channel.send(subscribed(Subscribe.Topic.TOPIC_NOTIFICATIONS))
        while (!channel.receive(20_000).notificationSync.access) { }
        FakeChat.send(FakeChatApp.POST, "Are you there?")
        suspend fun next(messages: Int): PhoneNotification {
            while (true) FakeChat.notificationIn(channel.receive(10_000))?.takeIf { it.messagesCount == messages }?.let { return it }
        }
        val chat = next(messages = 1)
        val reply = chat.actionsList.single { it.kind == PhoneNotification.Action.Kind.KIND_REPLY }
        channel.send(peerMessage { pressNotification = pressNotification(1, chat.id, chat.revision, reply.id, "Yes") })
        assertEquals("Yes", next(messages = 2).messagesList.last().text)
        channel.send(peerMessage { loadImage = imageRequest(chat.app.icon) })
        while (!channel.receive(5_000).image.hasPng()) { }
        channel.send(peerMessage { dismissNotifications = dismissNotifications(2, listOf(chat.id)) })
        while (chat.id !in channel.receive(5_000).notificationsRemoved.idsList) { }
        channel.send(subscribed())
    }

    private fun holdsWakeLock() = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("dumpsys power"))
        .use { it.readBytes().decodeToString() }.lineSequence().any { "PARTIAL_WAKE_LOCK" in it && "orbynx:transfer" in it && "ACQ=" in it }

    @Test fun aMacStaysConnectedWithoutTheAppOnScreen() = runBlocking(Dispatchers.IO) {
        assumeTrue("a Mac is linked", app.devices.devices.first().isEmpty())
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        val macKey = DeviceIdentity.generate()
        val couldReadNotifications = PhoneNotificationListener.isAllowed(app)
        try {
            withTimeout(60_000) {
                app.devices.trust(mac, macKey.publicKey)
                ForegroundService.start(app)
                waitUntil { foregroundServices() == setOf(".background.ForegroundService") }

                val phone = app.identity.loadOrCreate()
                val port = findPort(PhoneAnnouncer.serviceName(phone.fingerprint))
                val channel = SecureChannel.initiate(TCPConnection("127.0.0.1", port), macKey, phone.publicKey)
                channel.send(peerMessage { hello = mac })
                assertTrue(channel.receive(5_000).hasHello())
                channel.send(PING)
                assertEquals(PONG, channel.receive(5_000))
                channel.send(subscribed(Subscribe.Topic.TOPIC_BATTERY))
                assertTrue(channel.receive(5_000).hasBattery())
                channel.send(subscribed())
                channel.send(peerMessage { listFiles = fileListRequest(7, "", pageRequest(50)) })
                val answer = channel.receive(5_000)
                if (answer.hasFiles()) assertEquals(7, answer.files.id)
                else assertEquals(fileListFailure(7, FileListFailure.Reason.REASON_NO_ACCESS), answer.filesFailed)
                download(channel)
                useNotifications(channel)
                waitUntil { notificationTitles() == listOf("Connected to Test Mac") }

                app.sessions.unlink(mac.id)
                assertEquals(NOT_LINKED, channel.receive(5_000))
                waitUntil { foregroundServices().isEmpty() && notificationTitles().isEmpty() }

                // Linking again starts it again.
                app.devices.trust(mac, macKey.publicKey)
                ForegroundService.start(app)
                waitUntil { foregroundServices() == setOf(".background.ForegroundService") && notificationTitles() == listOf("Not connected") }
            }
        } finally {
            FakeChat.allowListener(app, couldReadNotifications)
            app.devices.revoke(mac.id)
        }
    }
}

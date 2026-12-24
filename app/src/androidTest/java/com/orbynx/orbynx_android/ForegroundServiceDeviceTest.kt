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
import com.orbynx.orbynx_android.communication.DeviceDescription
import com.orbynx.orbynx_android.communication.FileDownloadFailure
import com.orbynx.orbynx_android.communication.FileDownloadRequest
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.ImageRequest
import com.orbynx.orbynx_android.communication.NotificationCommand
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.PhoneNotification
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.communication.Topic
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.TCPConnection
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
 * The real services of the app, with no screen open. The test plays a Mac that
 * finds the phone with mDNS. It needs a phone without linked Macs, because it
 * uses the app's own database.
 */
@RunWith(AndroidJUnit4::class)
class ForegroundServiceDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OrbynxApplication
    private val mac = DeviceDescription("foreground-service-test", "Test Mac", "Mac15,3", "macOS 27.2", "computer")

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
            channel.send(PeerMessage.Download(FileDownloadRequest(1, file.name)))
            assertEquals(PeerMessage.DownloadFailed(FileDownloadFailure(1, FileDownloadFailure.Reason.NO_ACCESS)), channel.receive(5_000))
            return
        }
        val content = Random(1).nextBytes(20_000_000)
        file.writeBytes(content)
        try {
            channel.send(PeerMessage.Download(FileDownloadRequest(1, file.name)))
            assertEquals(content.size.toLong(), (channel.receive(5_000) as PeerMessage.Start).start.size)
            val received = ByteArrayOutputStream(content.size)
            var wasAwake = false
            while (true) {
                val message = channel.receive(5_000)
                if (message == PeerMessage.End(1)) break
                received.write((message as PeerMessage.Data).data.bytes)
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
        channel.send(PeerMessage.Subscribe(listOf(Topic.NOTIFICATIONS)))
        while ((channel.receive(20_000) as? PeerMessage.NotificationsSynced)?.sync?.access != true) Unit
        FakeChat.send(FakeChatApp.POST, "Are you there?")
        suspend fun next(messages: Int): PhoneNotification {
            while (true) FakeChat.notificationIn(channel.receive(10_000))?.takeIf { it.messages.size == messages }?.let { return it }
        }
        val chat = next(messages = 1)
        val reply = chat.actions.single { it.kind == PhoneNotification.Action.Kind.REPLY }
        channel.send(PeerMessage.Command(NotificationCommand.Press(1, chat.id, chat.revision, reply.id, "Yes")))
        assertEquals("Yes", next(messages = 2).messages.last().text)
        channel.send(PeerMessage.LoadImage(ImageRequest(chat.app.icon!!)))
        while (true) if ((channel.receive(5_000) as? PeerMessage.Image ?: continue).image.png != null) break
        channel.send(PeerMessage.Command(NotificationCommand.Clear(2, listOf(chat.id))))
        while (true) if (chat.id in ((channel.receive(5_000) as? PeerMessage.NotificationsRemoved)?.ids ?: continue)) break
        channel.send(PeerMessage.Subscribe(emptyList()))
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
                ForegroundService.startAll(app)
                waitUntil { foregroundServices().size == 5 }

                val phone = app.identity.loadOrCreate()
                val port = findPort(PhoneAnnouncer.serviceName(phone.fingerprint))
                val channel = SecureChannel.initiate(TCPConnection("127.0.0.1", port), macKey, phone.publicKey)
                channel.send(PeerMessage.Hello(mac))
                assertTrue(channel.receive(5_000) is PeerMessage.Hello)
                channel.send(PeerMessage.Ping)
                assertEquals(PeerMessage.Pong, channel.receive(5_000))
                channel.send(PeerMessage.Subscribe(listOf(Topic.BATTERY)))
                assertTrue(channel.receive(5_000) is PeerMessage.Battery)
                channel.send(PeerMessage.Subscribe(emptyList()))
                channel.send(PeerMessage.ListFiles(FileListRequest(7, "", PageRequest(50))))
                when (val answer = channel.receive(5_000)) {
                    is PeerMessage.Files -> assertEquals(7, answer.list.id)
                    is PeerMessage.FilesFailed -> assertEquals(FileListFailure(7, FileListFailure.Reason.NO_ACCESS), answer.failure)
                    else -> throw AssertionError("$answer")
                }
                download(channel)
                useNotifications(channel)
                waitUntil { notificationTitles() == listOf("Connected to Test Mac") }

                app.sessions.unlink(mac.id)
                assertEquals(PeerMessage.NotLinked, channel.receive(5_000))
                waitUntil { foregroundServices().isEmpty() && notificationTitles().isEmpty() }

                // Linking again starts them again.
                app.devices.trust(mac, macKey.publicKey)
                ForegroundService.startAll(app)
                waitUntil { foregroundServices().size == 5 && notificationTitles() == listOf("Not connected") }
            }
        } finally {
            FakeChat.allowListener(app, couldReadNotifications)
            app.devices.revoke(mac.id)
        }
    }
}

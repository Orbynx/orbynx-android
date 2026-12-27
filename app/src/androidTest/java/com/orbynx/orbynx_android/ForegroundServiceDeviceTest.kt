package com.orbynx.orbynx_android

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.app.UiAutomation
import android.content.Intent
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
import com.orbynx.orbynx_android.communication.mirrorEndedMessage
import com.orbynx.orbynx_android.communication.mirrorFrameReceived
import com.orbynx.orbynx_android.communication.mirrorStarted
import com.orbynx.orbynx_android.communication.mirrorStopped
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
import com.orbynx.protocol.MirrorEnded
import com.orbynx.protocol.MirrorVideo
import com.orbynx.protocol.PeerMessage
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

    /** With the app closed: the real recording of the screen, after a tap on the notification. */
    private suspend fun showScreen(channel: SecureChannel) {
        // Android remembers the answer, so its question opens and closes by itself.
        shell("appops set ${app.packageName} PROJECT_MEDIA allow")
        channel.send(subscribed(Subscribe.Topic.TOPIC_MIRRORING))
        assertTrue(channel.receive(5_000).hasMirrorReady())
        var isNewVideo = true
        suspend fun start(id: Int): MirrorVideo {
            channel.send(mirrorStarted(id))
            waitUntil { "Show this screen on Test Mac?" in notificationTitles() }
            app.getSystemService(NotificationManager::class.java).activeNotifications
                .single { it.notification.extras.getString(Notification.EXTRA_TITLE) == "Show this screen on Test Mac?" }
                .notification.contentIntent.send()
            isNewVideo = true
            return channel.receive(10_000).mirrorVideo
        }
        // Answers like the Mac, until there is a new video or the end.
        suspend fun watch(needsKey: Boolean = false, isEnough: (Int) -> Boolean = { false }): PeerMessage? {
            var frames = 0
            while (true) {
                val message = channel.receive(20_000)
                if (message.hasMirrorVideo()) isNewVideo = true
                if (!message.hasMirrorFrame()) return message
                val frame = message.mirrorFrame
                if (isNewVideo) assertTrue("a video starts with a key frame", frame.key)
                isNewVideo = false
                if (frame.more) continue
                frames += 1
                channel.send(mirrorFrameReceived(frame.id, frame.number, needsKey))
                if (isEnough(frames)) return null
            }
        }

        val upright = start(1)
        assertTrue("$upright", upright.height > upright.width && upright.height <= 1_920 && upright.parameters.size() > 8)
        watch { it == 1 }
        waitUntil { "Showing this screen on Test Mac" in notificationTitles() && holdsWakeLock("SCREEN_DIM_WAKE_LOCK", "orbynx:mirroring") }
        // The home screen stays upright, whatever the rotation is.
        shell("am start -W -a android.settings.SETTINGS")
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        val turned = checkNotNull(watch()).mirrorVideo
        assertEquals(upright.width to upright.height, turned.height to turned.width)
        // Also while nothing moves.
        assertTrue(checkNotNull(watch(needsKey = true)).hasMirrorVideo())
        watch { it == 1 }

        app.startService(Intent(app, ForegroundService::class.java).setAction("com.orbynx.orbynx_android.STOP_MIRRORING"))
        assertEquals(mirrorEndedMessage(1, MirrorEnded.Reason.REASON_STOPPED), watch())
        waitUntil { "Connected to Test Mac" in notificationTitles() && !holdsWakeLock("SCREEN_DIM_WAKE_LOCK", "orbynx:mirroring") }

        // Now the Mac ends it.
        assertEquals(2, start(2).id)
        channel.send(mirrorStopped(2))
        channel.send(PING)
        while (channel.receive(5_000) != PONG) { }
        waitUntil { "Connected to Test Mac" in notificationTitles() }
        channel.send(subscribed())
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .use { it.readBytes().decodeToString() }

    private fun holdsWakeLock(level: String = "PARTIAL_WAKE_LOCK", name: String = "orbynx:transfer") =
        shell("dumpsys power").lineSequence().any { level in it && name in it && "ACQ=" in it }

    @Test fun aMacStaysConnectedWithoutTheAppOnScreen() = runBlocking(Dispatchers.IO) {
        assumeTrue("a Mac is linked", app.devices.devices.first().isEmpty())
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        val macKey = DeviceIdentity.generate()
        val couldReadNotifications = PhoneNotificationListener.isAllowed(app)
        try {
            withTimeout(120_000) {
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
                showScreen(channel)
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
            shell("appops set ${app.packageName} PROJECT_MEDIA default")
            // Without this, the screen would stay turned.
            instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
            instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            shell("input keyevent KEYCODE_HOME")
            app.devices.revoke(mac.id)
        }
    }
}

package com.orbynx.orbynx_android

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.app.UiAutomation
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore.Downloads
import android.view.Display
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.background.ForegroundService
import com.orbynx.orbynx_android.communication.COMPUTER
import com.orbynx.orbynx_android.communication.NOT_LINKED
import com.orbynx.orbynx_android.communication.PING
import com.orbynx.orbynx_android.communication.PONG
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.communication.controlStateMessage
import com.orbynx.orbynx_android.communication.deviceDescription
import com.orbynx.orbynx_android.communication.dismissNotifications
import com.orbynx.orbynx_android.communication.fileDownloadFailure
import com.orbynx.orbynx_android.communication.fileDownloadRequest
import com.orbynx.orbynx_android.communication.fileData
import com.orbynx.orbynx_android.communication.fileEntry
import com.orbynx.orbynx_android.communication.fileEnded
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.fileListRequest
import com.orbynx.orbynx_android.communication.fileStart
import com.orbynx.orbynx_android.communication.imageRequest
import com.orbynx.orbynx_android.communication.keyPressed
import com.orbynx.orbynx_android.communication.mirrorEndedMessage
import com.orbynx.orbynx_android.communication.mirrorFrameReceived
import com.orbynx.orbynx_android.communication.mirrorStarted
import com.orbynx.orbynx_android.communication.mirrorStopped
import com.orbynx.orbynx_android.communication.offerEnd
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.orbynx_android.communication.pressNotification
import com.orbynx.orbynx_android.communication.subscribed
import com.orbynx.orbynx_android.communication.touch
import com.orbynx.orbynx_android.communication.typed
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.files.mac.MacDownload
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.TCPConnection
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.FileDownloadFailure
import com.orbynx.protocol.FileEntry
import com.orbynx.protocol.FileListFailure
import com.orbynx.protocol.MirrorEnded
import com.orbynx.protocol.MirrorVideo
import com.orbynx.protocol.OfferEnded
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PhoneNotification
import com.orbynx.protocol.PressKey
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.TouchScreen
import com.orbynx.protocol.copy
import com.orbynx.protocol.fileOffer
import com.orbynx.protocol.peerMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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

    /** Android adds one without a title when it groups several quiet ones. */
    private fun notificationTitles() = app.getSystemService(NotificationManager::class.java)
        .activeNotifications.mapNotNull { it.notification.extras.getString(Notification.EXTRA_TITLE) }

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

    /** The other way round, also with the app closed: the phone asks this Mac for a file and saves it. */
    private suspend fun loadFromMac(channel: SecureChannel) {
        channel.send(subscribed(Subscribe.Topic.TOPIC_COMPUTER))
        assertTrue("no page shows it", channel.receive(5_000).run { hasWatchComputer() && !watchComputer.live })
        channel.send(peerMessage { computerState = COMPUTER })
        withTimeout(5_000) { app.sessions.answering.first { mac.id in it } }
        val content = Random(2).nextBytes(2_000_000)
        app.downloads.start(mac.id, "Shared", listOf(fileEntry("Orbynx test.bin", FileEntry.Kind.KIND_FILE, 1, content.size.toLong())))
        try {
            val request = channel.receive(5_000).downloadFile
            assertEquals("Shared/Orbynx test.bin", request.path)
            channel.send(peerMessage { fileStart = fileStart(request.id, content.size.toLong(), 1) })
            for (part in content.asList().chunked(60_000)) channel.send(peerMessage { fileData = fileData(request.id, part.toByteArray()) })
            channel.send(fileEnded(request.id))
            waitUntil { app.downloads.all.value.single().isOver }
            val address = Uri.parse((app.downloads.all.value.single().state as MacDownload.State.Finished).address)
            assertTrue(content.contentEquals(app.contentResolver.openInputStream(address)!!.use { it.readBytes() }))
            app.contentResolver.delete(address, null, null)
        } finally {
            app.downloads.forget(mac.id)
        }
        channel.send(subscribed())
    }

    /** With the app closed: this Mac sends files. The user declines the first ones, and the others come without a question. */
    private suspend fun takeOffer(channel: SecureChannel) {
        channel.send(subscribed(Subscribe.Topic.TOPIC_OFFERS))
        assertTrue(channel.receive(5_000).hasOfferReady())
        suspend fun offer(offer: Long) = channel.send(peerMessage { offerFiles = fileOffer { id = offer; files = 2; size = 2_000_010; title = "Orbynx test" } })
        suspend fun press(title: String, button: String) {
            waitUntil { title in notificationTitles() }
            app.getSystemService(NotificationManager::class.java).activeNotifications
                .single { it.notification.extras.getString(Notification.EXTRA_TITLE) == title }
                .notification.actions.single { it.title == button }.actionIntent.send()
        }
        val question = "Test Mac wants to send 2 files"
        val asked = app.offers.asksFirst.value
        app.offers.askFirst(true)
        try {
            offer(1)
            press(question, "Decline")
        } finally {
            app.offers.askFirst(asked)
        }
        assertEquals(peerMessage { offerEnded = offerEnd(1, OfferEnded.Reason.REASON_DECLINED) }, channel.receive(5_000))
        waitUntil { question !in notificationTitles() }

        // Without the question, as it is at first.
        app.offers.askFirst(false)
        offer(2)
        val content = mapOf("Orbynx test/a.bin" to Random(3).nextBytes(2_000_000), "Orbynx test/b.txt" to ByteArray(10) { 65 })
        try {
            for ((index, file) in content.entries.withIndex()) {
                val request = channel.receive(5_000).downloadFile
                assertEquals(2L to index + 1, request.offered.offer to request.offered.number)
                channel.send(peerMessage { fileStart = fileStart(request.id, file.value.size.toLong(), 1).copy { path = file.key } })
                if (index == 0) {
                    waitUntil { "Receiving Orbynx test and more" in notificationTitles() }
                    waitUntil { holdsWakeLock() }
                }
                for (part in file.value.asList().chunked(60_000)) channel.send(peerMessage { fileData = fileData(request.id, part.toByteArray()) })
                channel.send(fileEnded(request.id))
            }
            assertEquals(peerMessage { offerEnded = offerEnd(2, OfferEnded.Reason.REASON_COMPLETE) }, channel.receive(5_000))
            waitUntil { "Received Orbynx test and more" in notificationTitles() }
            val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Orbynx")
            for ((path, bytes) in content) assertTrue(path, bytes.contentEquals(File(folder, path).readBytes()))
        } finally {
            app.offers.askFirst(asked)
            app.offers.forget(mac.id)
            app.contentResolver.delete(Downloads.EXTERNAL_CONTENT_URI, "${Downloads.RELATIVE_PATH} = ?", arrayOf("Download/Orbynx/Orbynx test/"))
        }
        waitUntil { notificationTitles().none { it == "Received Orbynx test and more" } }
        channel.send(subscribed())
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
        FakeChat.automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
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

    /**
     * With the app closed: touches, types and presses buttons in another app,
     * as the Mac's user does on the screen that it shows.
     */
    private suspend fun controlPhone(channel: SecureChannel) {
        val screen = 7
        val log = { shell("logcat -d -v raw -s ${TouchPadActivity.TAG}:I").lines().filter { it.isNotBlank() && !it.startsWith("---") } }
        suspend fun wait(what: String, isDone: () -> Boolean) = withTimeoutOrNull(10_000) { waitUntil(isDone) }
            ?: throw AssertionError("$what: ${log()} ${focus()}")
        suspend fun press(key: PressKey.Key) = channel.send(keyPressed(screen, key))

        channel.send(subscribed(Subscribe.Topic.TOPIC_CONTROL))
        assertEquals(controlStateMessage(false), channel.receive(5_000))
        allowControl(true)
        assertEquals(controlStateMessage(true), channel.receive(20_000))
        FakeChat.automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        press(PressKey.Key.KEY_HOME) // No screen is shown yet, so this must do nothing.
        shell("logcat -c")
        // Anew, also after a run that failed.
        shell("am start -W --activity-clear-task -n ${FakeChat.packageName}/${TouchPadActivity::class.java.name}")
        wait("opened") { log().any { it.startsWith("AT ") } && "TouchPad" in focus() }
        val (fieldX, fieldY) = log().last { it.startsWith("AT ") }.split(" ").drop(1).map { it.toInt() }

        channel.send(mirrorStarted(screen))
        waitUntil { "Show this screen on Test Mac?" in notificationTitles() }
        app.getSystemService(NotificationManager::class.java).activeNotifications
            .single { it.notification.extras.getString(Notification.EXTRA_TITLE) == "Show this screen on Test Mac?" }.notification.contentIntent.send()
        val video = channel.receive(10_000).mirrorVideo
        wait("the question is gone") { "TouchPad" in focus() }
        delay(500)
        val size = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).mode
        // In pixels of the phone's screen.
        suspend fun touch(phase: TouchScreen.Phase, x: Int, y: Int, time: Long = SystemClock.uptimeMillis()) = channel.send(
            touch(screen, phase, x * video.width / size.physicalWidth, y * video.height / size.physicalHeight, time, video.width, video.height),
        )
        suspend fun tap(x: Int, y: Int) {
            touch(TouchScreen.Phase.PHASE_DOWN, x, y)
            delay(60)
            touch(TouchScreen.Phase.PHASE_UP, x, y)
        }

        tap(500, 1_200)
        wait("tap") { "CLICK" in log() }
        val (x, y) = log().first { it.startsWith("DOWN") }.split(" ").drop(1).map { it.toInt() }
        assertTrue("$x $y", abs(x - 500) <= 2 && abs(y - 1_200) <= 2)

        shell("logcat -c")
        touch(TouchScreen.Phase.PHASE_DOWN, 500, 1_200)
        wait("long press") { "LONG" in log() }
        touch(TouchScreen.Phase.PHASE_UP, 500, 1_200)
        wait("let go") { log().any { it.startsWith("UP") } }
        assertTrue("${log()}", "CLICK" !in log())

        // A flick of 800 pixels in 200 ms, which is 4,000 pixels in a second.
        shell("logcat -c")
        touch(TouchScreen.Phase.PHASE_DOWN, 500, 1_800)
        for (step in 1..25) {
            delay(8)
            touch(TouchScreen.Phase.PHASE_MOVE, 500, 1_800 - step * 32)
        }
        touch(TouchScreen.Phase.PHASE_UP, 500, 1_000)
        wait("flick") { log().any { it.startsWith("UP") } }
        val flick = log().filter { it.startsWith("MOVE") || it.startsWith("UP") }.map { it.split(" ") }
        assertTrue("$flick", flick.size > 5 && abs(flick.last()[2].toInt() - 1_000) <= 2)
        // A busy emulator holds up single events, so not only the last one counts.
        assertTrue("$flick", flick.drop(flick.size / 2).any { it[4].toInt() in -9_000..-1_500 })

        tap(fieldX, fieldY)
        channel.send(typed(screen, "Hé 👩‍💻xy"))
        press(PressKey.Key.KEY_BACKSPACE)
        press(PressKey.Key.KEY_LEFT)
        press(PressKey.Key.KEY_DELETE)
        channel.send(typed(screen, "!"))
        press(PressKey.Key.KEY_ENTER)
        wait("typed") { log().any { it.startsWith("FIELD") } }
        assertEquals("FIELD ${EditorInfo.IME_ACTION_SEARCH} [Hé 👩‍💻!]", log().last { it.startsWith("FIELD") })

        val audio = app.getSystemService(AudioManager::class.java)
        fun volumes() = listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION).map(audio::getStreamVolume)
        val before = volumes()
        // While nothing plays, the first press only shows Android's slider, like the phone's own button.
        suspend fun pressVolume(key: PressKey.Key, isDone: () -> Boolean) {
            for (attempt in 1..6) {
                press(key)
                delay(700)
                if (isDone()) return
            }
            throw AssertionError("$key: $before ${volumes()}")
        }
        pressVolume(PressKey.Key.KEY_VOLUME_DOWN) { volumes().sum() < before.sum() }
        val lower = volumes()
        pressVolume(PressKey.Key.KEY_VOLUME_UP) { volumes().sum() > lower.sum() }

        press(PressKey.Key.KEY_NOTIFICATIONS)
        wait("notifications") { "NotificationShade" in focus() }
        press(PressKey.Key.KEY_BACK)
        wait("back") { "TouchPad" in focus() }
        press(PressKey.Key.KEY_RECENTS)
        wait("recents") { "Launcher" in focus() }
        // Not after Home: a key has no answer, so it could arrive only after this.
        shell("am start -W -n ${FakeChat.packageName}/${TouchPadActivity::class.java.name}")
        wait("open again") { "TouchPad" in focus() }
        press(PressKey.Key.KEY_HOME)
        wait("home") { "Launcher" in focus() }
        press(PressKey.Key.KEY_POWER_MENU)
        wait("power menu") { "Launcher" !in focus() }
        press(PressKey.Key.KEY_BACK)
        wait("menu closed") { "Launcher" in focus() }

        // Turns the screen off, and on again if Android goes on recording.
        val power = app.getSystemService(PowerManager::class.java)
        press(PressKey.Key.KEY_POWER)
        wait("screen off") { !power.isInteractive }
        delay(1_000)
        val isStillShown = "Showing this screen on Test Mac" in notificationTitles()
        if (isStillShown) {
            press(PressKey.Key.KEY_POWER)
            wait("screen on") { power.isInteractive }
        } else {
            shell("input keyevent KEYCODE_WAKEUP")
        }
        shell("wm dismiss-keyguard")
        channel.send(mirrorStopped(screen))
        channel.send(PING)
        while (channel.receive(5_000) != PONG) { }
        waitUntil { "Connected to Test Mac" in notificationTitles() }
        allowControl(false)
        while (channel.receive(5_000) != controlStateMessage(false)) { }
        channel.send(subscribed())
    }

    /** One for each display: the recording is another one. */
    private fun focus() = shell("dumpsys window").lines().filter { "mCurrentFocus" in it }.joinToString { it.trim() }

    private fun allowControl(isAllowed: Boolean) = FakeChat.allowControl(app, isAllowed)

    private fun shell(command: String) = FakeChat.shell(command)

    private fun holdsWakeLock(level: String = "PARTIAL_WAKE_LOCK", name: String = "orbynx:transfer") =
        shell("dumpsys power").lineSequence().any { level in it && name in it && "ACQ=" in it }

    @Test fun aMacStaysConnectedWithoutTheAppOnScreen() = runBlocking(Dispatchers.IO) {
        assumeTrue("a Mac is linked", app.devices.devices.first().isEmpty())
        FakeChat.automation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) {
            FakeChat.automation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        val macKey = DeviceIdentity.generate()
        val couldReadNotifications = PhoneNotificationListener.isAllowed(app)
        try {
            withTimeout(180_000) {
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
                loadFromMac(channel)
                takeOffer(channel)
                useNotifications(channel)
                showScreen(channel)
                controlPhone(channel)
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
            allowControl(false)
            shell("appops set ${app.packageName} PROJECT_MEDIA default")
            // Without this, the screen would stay turned.
            FakeChat.automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
            FakeChat.automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            shell("input keyevent KEYCODE_HOME")
            app.devices.revoke(mac.id)
        }
    }
}

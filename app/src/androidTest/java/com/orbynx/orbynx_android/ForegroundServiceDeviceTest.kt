package com.orbynx.orbynx_android

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.background.ForegroundService
import com.orbynx.orbynx_android.communication.DeviceDescription
import com.orbynx.orbynx_android.communication.FileListFailure
import com.orbynx.orbynx_android.communication.FileListRequest
import com.orbynx.orbynx_android.communication.PageRequest
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.SecureChannel
import com.orbynx.orbynx_android.communication.Topic
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.TCPConnection
import java.util.concurrent.Executors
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

    @Test fun aMacStaysConnectedWithoutTheAppOnScreen() = runBlocking(Dispatchers.IO) {
        assumeTrue("a Mac is linked", app.devices.devices.first().isEmpty())
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        val macKey = DeviceIdentity.generate()
        try {
            withTimeout(60_000) {
                app.devices.trust(mac, macKey.publicKey)
                ForegroundService.startAll(app)
                waitUntil { foregroundServices().size == 3 }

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
                waitUntil { notificationTitles() == listOf("Connected to Test Mac") }

                app.sessions.unlink(mac.id)
                assertEquals(PeerMessage.NotLinked, channel.receive(5_000))
                waitUntil { foregroundServices().isEmpty() && notificationTitles().isEmpty() }

                // Linking again starts them again.
                app.devices.trust(mac, macKey.publicKey)
                ForegroundService.startAll(app)
                waitUntil { foregroundServices().size == 3 && notificationTitles() == listOf("Not connected") }
            }
        } finally {
            app.devices.revoke(mac.id)
        }
    }
}

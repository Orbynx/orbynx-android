package com.orbynx.orbynx_android

import android.net.TetheringManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.devices.session.announce
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.security.DeviceIdentity
import com.orbynx.orbynx_android.shared.LocalNetwork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The announcement with the system's real mDNS responder. */
@RunWith(AndroidJUnit4::class)
class PhoneAnnouncerDeviceTest {
    @Test
    fun theNameIsOnTheNetworkUntilItStops(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 37) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        val nsd = context.getSystemService(NsdManager::class.java)
        val fingerprint = DeviceIdentity.generate().fingerprint
        val name = PhoneAnnouncer.serviceName(fingerprint)
        val found = MutableStateFlow(emptySet<String>())
        val search = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) = found.update { it + info.serviceName }
            override fun onServiceLost(info: NsdServiceInfo) = found.update { it - info.serviceName }
        }
        nsd.discoverServices(PhoneAnnouncer.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, search)
        try {
            withTimeout(30_000) {
                val mac = TrustedMac("mac", "Mac", "Mac15,3", "macOS 27.2", ByteArray(32), "f", 0)
                val job = launch { PhoneAnnouncer(flowOf(listOf(mac)), { fingerprint }, {}, flowOf(Unit), announce = nsd::announce).run() }
                found.first { name in it }
                job.cancelAndJoin()
                found.first { name !in it }
            }
        } finally {
            nsd.stopServiceDiscovery(search)
        }
    }

    /** With the phone's real hotspot, which only the shell may start. */
    @SdkSuppress(minSdkVersion = 36)
    @Test
    fun startingAndStoppingTheHotspotAnnouncesAnew(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val tethering = context.getSystemService(TetheringManager::class.java)
        val request = TetheringManager.TetheringRequest.Builder(TetheringManager.TETHERING_WIFI).build()
        instrumentation.uiAutomation.adoptShellPermissionIdentity()
        val nsd = context.getSystemService(NsdManager::class.java)
        val fingerprint = DeviceIdentity.generate().fingerprint
        val announcements = MutableStateFlow(0)
        val mac = TrustedMac("mac", "Mac", "Mac15,3", "macOS 27.2", ByteArray(32), "f", 0)
        val announcer = PhoneAnnouncer(flowOf(listOf(mac)), { fingerprint }, {}, LocalNetwork.changes(context)) { name, port ->
            announcements.update { it + 1 }
            nsd.announce(name, port)
        }
        val job = launch { announcer.run() }
        try {
            withTimeout(60_000) {
                repeat(2) {
                    settled(announcements)
                    var before = announcements.value
                    val error = CompletableDeferred<Int?>()
                    tethering.startTethering(request, context.mainExecutor, object : TetheringManager.StartTetheringCallback {
                        override fun onTetheringStarted() { error.complete(null) }
                        override fun onTetheringFailed(code: Int) { error.complete(code) }
                    })
                    val code = error.await()
                    assumeTrue("this device can't start a hotspot: $code", code == null)
                    announcements.first { it > before }

                    settled(announcements)
                    before = announcements.value
                    val stopped = CompletableDeferred<Boolean>()
                    tethering.stopTethering(request, context.mainExecutor, object : TetheringManager.StopTetheringCallback {
                        override fun onStopTetheringSucceeded() { stopped.complete(true) }
                        override fun onStopTetheringFailed(code: Int) { stopped.complete(false) }
                    })
                    assertTrue(stopped.await())
                    announcements.first { it > before }
                }
            }
        } finally {
            job.cancelAndJoin()
            // Never leaves it on after a failure. Does nothing if it is off.
            tethering.stopTethering(request, context.mainExecutor, object : TetheringManager.StopTetheringCallback {})
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    /** Longer than the announcer waits after a change. */
    private suspend fun settled(announcements: MutableStateFlow<Int>) {
        do {
            val before = announcements.value
            delay(2_500)
        } while (announcements.value != before)
    }
}

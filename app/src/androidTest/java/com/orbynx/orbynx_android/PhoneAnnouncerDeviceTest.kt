package com.orbynx.orbynx_android

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.devices.session.announce
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.security.DeviceIdentity
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
                val job = launch { PhoneAnnouncer(flowOf(listOf(mac)), { fingerprint }, {}, announce = nsd::announce).run() }
                found.first { name in it }
                job.cancelAndJoin()
                found.first { name !in it }
            }
        } finally {
            nsd.stopServiceDiscovery(search)
        }
    }
}

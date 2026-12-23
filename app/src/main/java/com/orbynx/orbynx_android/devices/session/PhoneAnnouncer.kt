package com.orbynx.orbynx_android.devices.session

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.shared.TCPConnection
import java.io.IOException
import java.net.ServerSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Lets linked Macs see that this phone is on the network. It announces a name
 * with mDNS, and accepts connections on the port behind it. The phone never
 * looks for Macs.
 *
 * A visitor is unknown: anyone on the network can connect.
 */
class PhoneAnnouncer(
    private val macs: Flow<List<TrustedMac>>,
    /** This phone's identity fingerprint. Blocking. */
    private val fingerprint: () -> String,
    /**
     * Talks to a visitor, on an IO thread. Its connection is closed afterwards.
     * Cancelled when the announcement ends.
     */
    private val answer: suspend (TCPConnection) -> Unit,
    private val retryMillis: Long = 10_000,
    /** Keeps the name on the network until cancelled. Returns if that failed. */
    private val announce: suspend (name: String, port: Int) -> Unit,
) {
    /**
     * Announces this phone while a Mac is linked, until cancelled. Throws a
     * `SecurityError` if this phone's identity can't be read.
     */
    suspend fun run() = macs.map { it.isNotEmpty() }.distinctUntilChanged().collectLatest { isLinked ->
        if (!isLinked) return@collectLatest
        val name = serviceName(withContext(Dispatchers.IO) { fingerprint() })
        while (true) {
            try {
                announceOnce(name)
            } catch (_: IOException) {
                // No port was free, or the system closed it.
            }
            delay(retryMillis)
        }
    }

    private suspend fun announceOnce(name: String) = withContext(Dispatchers.IO) {
        val door = ServerSocket(0)
        coroutineScope {
            launch { acceptVisitors(door) }
            try {
                announce(name, door.localPort)
            } finally {
                // Inside the scope, which waits for `accept`. Only this ends it: it ignores cancellation.
                door.close()
                coroutineContext.cancelChildren()
            }
        }
    }

    private fun CoroutineScope.acceptVisitors(door: ServerSocket) {
        while (true) {
            val visitor = try {
                TCPConnection(door.accept())
            } catch (e: IOException) {
                if (door.isClosed) return
                throw e
            }
            // Also closed if it was cancelled before it started.
            launch { answer(visitor) }.invokeOnCompletion { visitor.close() }
        }
    }

    companion object {
        /** Shared contract with the Mac. */
        const val SERVICE_TYPE = "_orbynx._tcp"

        /** The first 16 hex digits of the fingerprint. Shared contract with the Mac. */
        fun serviceName(fingerprint: String): String = fingerprint.take(16)
    }
}

/** The system's mDNS responder, for [PhoneAnnouncer]. */
suspend fun NsdManager.announce(name: String, port: Int) = suspendCancellableCoroutine { continuation ->
    val listener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = continuation.resume(Unit)
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
    }
    val service = NsdServiceInfo().apply {
        serviceName = name
        serviceType = PhoneAnnouncer.SERVICE_TYPE
        setPort(port)
    }
    registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
    continuation.invokeOnCancellation {
        try {
            unregisterService(listener)
        } catch (_: IllegalArgumentException) {
            // It failed to register just now, so there is nothing to remove.
        }
    }
}

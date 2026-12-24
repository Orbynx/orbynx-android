package com.orbynx.orbynx_android.shared

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import javax.net.SocketFactory
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

object LocalNetwork {
    /**
     * The system's `ConnectivityManager.ACTION_TETHER_STATE_CHANGED`, which is
     * not in the SDK. The public callback for it needs Android 16.
     */
    private const val HOTSPOT_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"

    /**
     * Emits at once, and whenever this phone joins a Wi-Fi or its own hotspot
     * starts or stops. It may emit more often than that.
     */
    fun changes(context: Context): Flow<Unit> = callbackFlow {
        trySend(Unit)
        val hotspot = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { trySend(Unit) }
        }
        val wifi = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
        }
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        // Exported, because the sender is not the system's own user. Only the system may send this action.
        context.registerReceiver(hotspot, IntentFilter(HOTSPOT_CHANGED), Context.RECEIVER_EXPORTED)
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifi,
        )
        awaitClose {
            context.unregisterReceiver(hotspot)
            connectivity.unregisterNetworkCallback(wifi)
        }
    }.conflate()

    /**
     * True for an IPv4 address of a private or link-local network, the only
     * kind the Mac puts in its QR code. The code is untrusted: it must not be
     * able to send the phone to a server on the internet.
     */
    fun isLocalAddress(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val bytes = parts.map { part ->
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255 || value.toString() != part) return false
            value
        }
        return when (bytes[0]) {
            10 -> true
            172 -> bytes[1] in 16..31
            192 -> bytes[1] == 168
            169 -> bytes[1] == 254
            else -> false
        }
    }

    /**
     * Sockets on the network that reaches [host] directly. Without this,
     * Android sends traffic over mobile data or a VPN when the Wi-Fi has no
     * internet access.
     */
    fun socketFactory(context: Context, host: String): SocketFactory {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val address = InetAddresses.parseNumericAddress(host)
        @Suppress("DEPRECATION") // The replacement is a callback, not a snapshot.
        val network = connectivity.allNetworks.firstOrNull { network ->
            val isVpn = connectivity.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ?: true
            !isVpn && connectivity.getLinkProperties(network)?.routes
                ?.any { !it.isDefaultRoute && it.matches(address) } == true
        }
        return network?.socketFactory ?: SocketFactory.getDefault()
    }
}

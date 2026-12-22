package com.orbynx.orbynx_android.shared

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.NetworkCapabilities
import javax.net.SocketFactory

object LocalNetwork {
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

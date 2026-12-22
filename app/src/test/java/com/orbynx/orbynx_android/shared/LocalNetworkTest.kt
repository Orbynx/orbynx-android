package com.orbynx.orbynx_android.shared

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkTest {
    @Test fun acceptsPrivateAndLinkLocalAddresses() {
        for (host in listOf("10.0.0.2", "172.16.0.1", "172.31.255.255", "192.168.1.10", "169.254.3.4")) {
            assertTrue(host, LocalNetwork.isLocalAddress(host))
        }
    }

    @Test fun rejectsEverythingElse() {
        val hosts = listOf(
            "", "8.8.8.8", "127.0.0.1", "0.0.0.0", "172.15.0.1", "172.32.0.1", "192.169.0.1", "example.com",
            "10.0.0", "10.0.0.256", "10.0.0.01", "10.0.0.+1", "10.0.0.1.evil.com", "::1",
        )
        for (host in hosts) assertFalse(host, LocalNetwork.isLocalAddress(host))
    }
}

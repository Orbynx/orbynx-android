package com.orbynx.orbynx_android.background

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionStatusTest {
    @Test fun itNamesTheConnectedMacs() {
        assertEquals("Not connected", connectionStatus(emptyList()).title)
        assertEquals("Connected to Studio", connectionStatus(listOf("Studio")).title)
        assertEquals(ConnectionStatus("Connected to 2 Macs", "Studio, Air"), connectionStatus(listOf("Studio", "Air")))
    }
}

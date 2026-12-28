package com.orbynx.orbynx_android.background

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionStatusTest {
    @Test fun itNamesTheConnectedMacs() {
        assertEquals("Not connected", connectionStatus(emptyList()).title)
        assertEquals("Connected to Studio", connectionStatus(listOf("Studio")).title)
        assertEquals(ConnectionStatus("Connected to 2 Macs", "Studio, Air"), connectionStatus(listOf("Studio", "Air")))
        assertEquals(ConnectionStatus("Connected to Studio", "Sending files…"), connectionStatus(listOf("Studio"), isSending = true))
        assertEquals("Downloading files…", connectionStatus(listOf("Studio", "Air"), isReceiving = true).text)
        assertEquals("Sending and downloading files…", connectionStatus(listOf("Studio"), isSending = true, isReceiving = true).text)
        assertEquals("Not connected", connectionStatus(emptyList(), isSending = true).title)
        assertEquals("Showing this screen on Studio", connectionStatus(listOf("Studio", "Air"), isSending = true, watcher = "Studio").title)
        assertEquals(
            ConnectionStatus("Showing this screen on Studio", "Your Mac sees and controls this phone."),
            connectionStatus(listOf("Studio"), watcher = "Studio", canControl = true),
        )
    }
}

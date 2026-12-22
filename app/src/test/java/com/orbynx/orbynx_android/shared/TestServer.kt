package com.orbynx.orbynx_android.shared

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** A loopback server that runs [handler] for each connection, then closes it. */
class TestServer(private val handler: (Socket) -> Unit) : AutoCloseable {
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { socket.use { runCatching { handler(it) } } }
            }
        }
    }

    override fun close() = server.close()

    companion object {
        /** Sends every frame back, as the Mac does today. */
        fun echo() = TestServer { socket ->
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            while (true) {
                val payload = ByteArray(input.readUnsignedShort()).also(input::readFully)
                output.write(MessageFrame.encode(payload))
            }
        }
    }
}

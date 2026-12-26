package com.orbynx.orbynx_android.communication

import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.protocol.PeerMessage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** The test plays the Mac: it says things, or hangs up with an error. */
class FakeMessageChannel(override val remotePublicKey: ByteArray = ByteArray(32) { 7 }) : MessageChannel {
    override val verificationCode = "048291"
    val sent = MutableStateFlow<List<PeerMessage>>(emptyList())
    val incoming = Channel<PeerMessage>(Channel.UNLIMITED)
    var closed = false

    /** The type that can no longer be sent, because the Mac is gone. */
    var failsToSend: PeerMessage? = null

    /** The Mac no longer reads, so sending waits. */
    var isStuck = false

    /** The message that never leaves, while others do. */
    var stuckMessage: PeerMessage? = null

    override suspend fun send(message: PeerMessage) {
        if (isStuck || message == stuckMessage) awaitCancellation()
        if (closed || message == failsToSend) {
            incoming.close(NetworkError.ConnectionClosed())
            throw NetworkError.ConnectionClosed()
        }
        sent.value += message
    }

    override suspend fun receive(timeoutMillis: Long) =
        withTimeoutOrNull(timeoutMillis) { incoming.receive() } ?: throw NetworkError.TimedOut()

    override fun close() {
        closed = true
        incoming.close(NetworkError.ConnectionClosed())
    }

    fun says(message: PeerMessage) {
        incoming.trySend(message)
    }

    fun hangsUp(error: Exception = NetworkError.ConnectionClosed()) = incoming.close(error)
}

package com.orbynx.orbynx_android.pairing

import com.orbynx.orbynx_android.communication.CommunicationService
import com.orbynx.orbynx_android.devices.LinkedMac
import com.orbynx.orbynx_android.shared.LocalNetwork
import com.orbynx.orbynx_android.shared.NetworkError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why a scanned code did not lead to a connection. The message is for the user. */
sealed class PairingError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidCode : PairingError("This isn't an Orbynx pairing code. Scan the code shown on your Mac.")
    class ExpiredCode : PairingError("This code has expired. Create a new one on your Mac. If it keeps happening, check this phone's clock.")
    class NotLocal : PairingError("This code points outside your local network, so Orbynx didn't connect.")
    class Network(error: NetworkError) : PairingError(error.message.orEmpty(), error)
    class WrongReply : PairingError("The Mac's reply didn't match the message that was sent.")
    class Storage(cause: Throwable) : PairingError("The Mac answered, but it couldn't be saved on this phone.", cause)
}

sealed interface PairingState {
    data object Idle : PairingState
    data class Connecting(val host: String) : PairingState

    /** The Mac answered the test message. It is not trusted yet. */
    data class Connected(val mac: LinkedMac, val roundTripMillis: Long) : PairingState
    data class Failed(val error: PairingError) : PairingState
}

/**
 * Uses a pairing session the Mac created: reads its scanned QR code, connects
 * to it and checks that messages get through. The phone never creates
 * sessions.
 *
 * The checked connection stays open in [CommunicationService]. The handshake
 * and the user's approval will follow the check here.
 */
class PairingService(
    private val communication: CommunicationService,
    private val saveConnectedMac: suspend (host: String, port: Int) -> LinkedMac,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val isLocalAddress: (String) -> Boolean = LocalNetwork::isLocalAddress,
) {
    private val _state = MutableStateFlow<PairingState>(PairingState.Idle)
    val state: StateFlow<PairingState> = _state.asStateFlow()

    /**
     * Connects to the Mac that shows [scannedText]. The result is in [state].
     * To stop it, cancel the calling coroutine first, then call [cancel].
     */
    suspend fun connect(scannedText: String) {
        try {
            _state.value = link(scannedText)
        } catch (e: PairingError) {
            communication.disconnect()
            _state.value = PairingState.Failed(e)
        }
    }

    /** Ends the attempt or the connection and returns to [PairingState.Idle]. */
    fun cancel() {
        communication.disconnect()
        _state.value = PairingState.Idle
    }

    private suspend fun link(scannedText: String): PairingState.Connected {
        val payload = PairingPayload.decode(scannedText) ?: throw PairingError.InvalidCode()
        if (payload.expiresAtSeconds <= nowMillis() / 1000) throw PairingError.ExpiredCode()
        if (!isLocalAddress(payload.host)) throw PairingError.NotLocal()

        _state.value = PairingState.Connecting(payload.host)
        val started: Long
        val reply = try {
            communication.connect(payload.host, payload.port)
            started = System.nanoTime()
            communication.exchange(TEST_MESSAGE.toByteArray())
        } catch (e: NetworkError) {
            throw PairingError.Network(e)
        }
        val roundTripMillis = (System.nanoTime() - started) / 1_000_000
        if (!reply.contentEquals(TEST_MESSAGE.toByteArray())) throw PairingError.WrongReply()

        val mac = try {
            saveConnectedMac(payload.host, payload.port)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw PairingError.Storage(e)
        }
        return PairingState.Connected(mac, roundTripMillis)
    }

    companion object {
        /** The Mac echoes it back. The handshake will replace this exchange. */
        const val TEST_MESSAGE = "hello from android"
    }
}

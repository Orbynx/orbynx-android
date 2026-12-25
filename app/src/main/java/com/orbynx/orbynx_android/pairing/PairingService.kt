package com.orbynx.orbynx_android.pairing

import com.orbynx.orbynx_android.communication.MessageChannel
import com.orbynx.orbynx_android.communication.SecureChannelError
import com.orbynx.orbynx_android.communication.isValid
import com.orbynx.orbynx_android.devices.storage.DeviceStorageError
import com.orbynx.orbynx_android.devices.storage.DeviceStorageManager
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.PairReject
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.empty
import com.orbynx.protocol.pairReject
import com.orbynx.protocol.pairRequest
import com.orbynx.protocol.peerMessage
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/** Why the phone was not linked. The message is for the user. */
sealed class PairingError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidCode : PairingError("This isn't an Orbynx pairing code. Scan the code shown on your Mac.")
    class ExpiredCode : PairingError("This code has expired. Create a new one on your Mac. If it keeps happening, check this phone's clock.")
    class NotLocal : PairingError("This code points outside your local network, so Orbynx didn't connect.")

    /** A user said that the codes don't match, or left. */
    class Declined : PairingError("The devices weren't linked. Create a new code on your Mac to try again.")
    class Refused : PairingError("Your Mac refused to link this phone. Its screen shows why.")

    /** This phone trusts the Mac, but the Mac may not trust this phone. */
    class NotFinished : PairingError("Your Mac didn't finish linking. Create a new code on it and scan that one.")
    class Network(error: NetworkError) : PairingError(error.message.orEmpty(), error)
    class Channel(error: SecureChannelError) : PairingError(error.message.orEmpty(), error)

    /** The Mac's id or key conflicts with a trusted Mac. */
    class Conflict(error: DeviceStorageError) : PairingError(error.message.orEmpty(), error)

    /** This phone's own key can't be used. */
    class PhoneIdentity(error: SecurityError) : PairingError(error.message.orEmpty(), error)
    class Storage(cause: Throwable) : PairingError("The Mac couldn't be saved on this phone.", cause)
}

sealed interface PairingState {
    data object Idle : PairingState
    data class Connecting(val host: String) : PairingState

    /** Ask the user whether the Mac shows the same [code]. */
    data class Confirm(val macName: String, val code: String) : PairingState

    /** Confirmed here. Waiting for the Mac's user. */
    data class WaitingForMac(val macName: String, val code: String) : PairingState
    data class Linked(val macName: String) : PairingState
    data class Failed(val error: PairingError) : PairingState
}

/**
 * Links this phone to the Mac whose QR code was scanned. The phone's side of
 * the Mac's `PairingExchange`:
 *
 *     Noise handshake, then encrypted:
 *     phone → pairRequest    the session id proves that the phone saw the code
 *     Mac   → pairDetails    both screens show the six digits
 *     phone → pairConfirm    this phone's user approved
 *     Mac   → pairAccept     both users approved in time; the phone saves the Mac
 *     phone → pairStored     the Mac saves the phone, then hangs up
 *
 * Nothing is saved unless this phone's user confirmed the digits. Call
 * everything on the main thread.
 */
class PairingService(
    private val validator: PairingSessionValidator,
    private val devices: DeviceStorageManager,
    private val describeThisPhone: () -> DeviceDescription,
    /** Connects to the session's Mac and runs the handshake against its key. */
    private val openChannel: suspend (PairingPayload) -> MessageChannel,
) {
    private val _state = MutableStateFlow<PairingState>(PairingState.Idle)
    val state: StateFlow<PairingState> = _state.asStateFlow()
    private var decision = CompletableDeferred<Boolean>()

    /**
     * Links with the Mac that shows [scannedText]. The result is in [state].
     * To stop it, cancel the calling coroutine first, then call [reset].
     */
    suspend fun connect(scannedText: String) {
        decision = CompletableDeferred()
        val result = try {
            PairingState.Linked(link(scannedText, decision).name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PairingState.Failed(pairingError(e))
        }
        // The user left meanwhile: the state may belong to another attempt.
        currentCoroutineContext().ensureActive()
        _state.value = result
    }

    /** The user compared the codes. Ignored unless [state] asks for it. */
    fun decide(codesMatch: Boolean) {
        if (_state.value is PairingState.Confirm) decision.complete(codesMatch)
    }

    fun reset() {
        _state.value = PairingState.Idle
    }

    private suspend fun link(scannedText: String, decision: Deferred<Boolean>): TrustedMac {
        val session = withContext(Dispatchers.IO) { validator.validate(scannedText) }
        _state.value = PairingState.Connecting(session.host)
        val channel = openChannel(session)
        try {
            val phone = withContext(Dispatchers.IO) { describeThisPhone() }
            val request = pairRequest {
                sessionId = session.sessionId.toString()
                device = phone
            }
            channel.send(peerMessage { pairRequest = request })
            val mac = channel.expect(ContentCase.PAIR_DETAILS, STEP_MILLIS).pairDetails
            if (!mac.isValid(expectedKind = DeviceDescription.Kind.KIND_COMPUTER)) throw SecureChannelError.UnexpectedMessage()
            try {
                devices.checkCanTrust(mac.id, channel.remotePublicKey)
            } catch (e: DeviceStorageError) {
                channel.tell(reject(PairReject.Reason.REASON_REFUSED))
                throw e
            }
            awaitBothUsers(mac.name.trim(), channel, decision)
            return save(mac, channel)
        } finally {
            channel.close()
        }
    }

    /**
     * Returns once this phone's user and then the Mac approved. It listens to
     * the Mac all the time, so the user finds out at once if the Mac's user
     * declines, the session expires or the connection ends.
     */
    private suspend fun awaitBothUsers(macName: String, channel: MessageChannel, decision: Deferred<Boolean>) = coroutineScope {
        val accepted = async { channel.expect(ContentCase.PAIR_ACCEPT, APPROVAL_MILLIS) }
        _state.value = PairingState.Confirm(macName, channel.verificationCode)
        val codesMatch = select {
            // First, so that an early answer never counts as this user's approval.
            accepted.onAwait { throw SecureChannelError.UnexpectedMessage() }
            decision.onAwait { it }
        }
        if (!codesMatch) {
            channel.tell(reject(PairReject.Reason.REASON_DECLINED))
            throw PairingError.Declined()
        }
        _state.value = PairingState.WaitingForMac(macName, channel.verificationCode)
        channel.tell(peerMessage { pairConfirm = empty { } })
        accepted.await()
    }

    /** Saves the Mac, tells it so, and waits for it to save this phone. */
    private suspend fun save(mac: DeviceDescription, channel: MessageChannel): TrustedMac {
        // Leaving the screen must not stop it between the two.
        val saved = withContext(NonCancellable) {
            val saved = devices.trust(mac, channel.remotePublicKey)
            try {
                channel.send(peerMessage { pairStored = empty { } })
            } catch (_: NetworkError) {
                throw PairingError.NotFinished()
            }
            saved
        }
        // The Mac hangs up when it is done, and says so first if it failed.
        try {
            channel.receive(STEP_MILLIS)
        } catch (_: NetworkError.ConnectionClosed) {
            return saved
        } catch (_: NetworkError) {
            throw PairingError.NotFinished()
        }
        throw PairingError.NotFinished()
    }

    /** Sends a message that the Mac may be gone for. What it said last, or its silence, is the error to report. */
    private suspend fun MessageChannel.tell(message: PeerMessage) {
        try {
            send(message)
        } catch (_: NetworkError) {
            // The channel is closed now, so whoever is receiving finds out.
        }
    }

    private fun reject(why: PairReject.Reason): PeerMessage = peerMessage { pairReject = pairReject { reason = why } }

    private suspend fun MessageChannel.expect(content: ContentCase, timeoutMillis: Long): PeerMessage {
        val message = receive(timeoutMillis)
        return when (message.contentCase) {
            content -> message
            ContentCase.PAIR_REJECT -> throw when (message.pairReject.reason) {
                PairReject.Reason.REASON_EXPIRED -> PairingError.ExpiredCode()
                PairReject.Reason.REASON_DECLINED -> PairingError.Declined()
                else -> PairingError.Refused() // Also a reason that this version doesn't know.
            }
            else -> throw SecureChannelError.UnexpectedMessage()
        }
    }

    private fun pairingError(e: Exception): PairingError = when (e) {
        is PairingError -> e
        is NetworkError -> PairingError.Network(e)
        is IOException -> PairingError.Network(NetworkError.Failed(e)) // The system refused to make a socket.
        is SecureChannelError -> PairingError.Channel(e)
        is DeviceStorageError -> PairingError.Conflict(e)
        is SecurityError -> PairingError.PhoneIdentity(e)
        else -> PairingError.Storage(e)
    }

    private companion object {
        const val STEP_MILLIS = 10_000L

        /** Longer than the Mac's session can last, so the Mac decides when it is over. */
        const val APPROVAL_MILLIS = 180_000L
    }
}

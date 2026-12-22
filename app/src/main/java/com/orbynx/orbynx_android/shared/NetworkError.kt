package com.orbynx.orbynx_android.shared

import java.io.IOException

/** Errors of the TCP transport. The message can be shown to the user. */
sealed class NetworkError(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** Nothing listens at the address. */
    class ConnectionRefused : NetworkError("The Mac refused the connection. Keep its Link New Device screen open.")

    /** Closed by the peer, by this side, or in the middle of a frame. */
    class ConnectionClosed : NetworkError("The Mac closed the connection.")

    class TimedOut : NetworkError("The Mac did not answer in time. Check that both devices are on the same Wi-Fi network.")

    class Unreachable : NetworkError("The Mac can't be reached. Check that both devices are on the same Wi-Fi network.")

    /** The system blocked local network access. */
    class NotPermitted : NetworkError("Orbynx is not allowed to use the local network. Allow it in Settings.")

    class FrameTooLarge(size: Int) :
        NetworkError("A message of $size bytes is larger than the ${MessageFrame.MAX_PAYLOAD_LENGTH}-byte limit.")

    class EmptyFrame : NetworkError("An empty message is not allowed.")

    class Failed(cause: Throwable) : NetworkError("The network failed. Try again.", cause)
}

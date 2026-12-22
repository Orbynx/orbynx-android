package com.orbynx.orbynx_android.security

/** Errors of key storage. They never contain key material. */
sealed class SecurityError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Something is stored but cannot be read. It is never replaced silently. */
    class Unreadable(cause: Throwable? = null) :
        SecurityError("This phone's identity can't be read.", cause)

    class AlreadyExists : SecurityError("This phone already has an identity.")

    class Failed(cause: Throwable) : SecurityError("This phone's secure storage failed.", cause)
}

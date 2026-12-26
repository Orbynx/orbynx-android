package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.security.SecurityError

/**
 * Keeps this phone online: linked Macs find it, open a session and get an
 * answer to each heartbeat.
 */
class PresenceService(private val announcer: PhoneAnnouncer) : BackgroundService {
    override suspend fun run() = try {
        announcer.run()
    } catch (_: SecurityError) {
        // The home screen already says that the identity can't be read.
    }
}

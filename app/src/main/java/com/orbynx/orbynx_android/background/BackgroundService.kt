package com.orbynx.orbynx_android.background

import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.devices.session.PhoneAnnouncer
import com.orbynx.orbynx_android.files.PhoneFiles
import com.orbynx.orbynx_android.security.SecurityError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Work for linked Macs that goes on when the app is closed. It knows nothing
 * about Android services: a [ForegroundService] creates it and keeps it alive.
 */
interface BackgroundService {
    /** Works until cancelled. Returns early only if it can't work at all. */
    suspend fun run()
}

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

/** Sends the battery and the screen time to the connected Macs that subscribed to them. */
class ReportService(private val sessions: MacSessions) : BackgroundService {
    override suspend fun run() = sessions.publish()
}

/** Lists this phone's folders for the connected Macs that ask for them. */
class FileService(private val sessions: MacSessions, private val files: PhoneFiles) : BackgroundService {
    override suspend fun run() = sessions.answerFiles { withContext(Dispatchers.IO) { files.list(it) } }
}

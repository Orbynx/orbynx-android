package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.files.PhoneFiles
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Sends this phone's files to the connected Macs that download them. */
class TransferService(
    private val sessions: MacSessions,
    private val files: PhoneFiles,
    /** Keeps the phone from sleeping until cancelled. */
    private val stayAwake: suspend () -> Unit,
) : BackgroundService {
    override suspend fun run() = coroutineScope {
        // Only during a transfer: a phone that never sleeps is soon empty.
        launch { sessions.isSending.collectLatest { if (it) stayAwake() } }
        sessions.sendFiles(files::read)
    }
}

package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.communication.FileLimits
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.devices.session.StreamLine
import com.orbynx.protocol.FileDownloadRequest
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update

/** Sends this phone's files to the connected Macs that download them, and keeps it awake meanwhile. */
class TransferService(
    /** The whole answer to a request. Never fails. */
    private val read: (FileDownloadRequest) -> Flow<PeerMessage>,
    /** Keeps the phone from sleeping until cancelled. */
    private val stayAwake: suspend () -> Unit,
) : MacFeature, BackgroundService {
    /** How many files are being sent now, to all Macs. */
    private val open = MutableStateFlow(0)

    /** Whether a Mac waits for the rest of a file. It stays `true` for a moment, so that it doesn't flicker between files. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val isSending: Flow<Boolean> = open
        .map { it > 0 }
        .distinctUntilChanged()
        .transformLatest {
            if (!it) delay(SENDING_LINGER_MILLIS)
            emit(it)
        }
        .onStart { emit(false) }
        .distinctUntilChanged()

    override val lines = listOf(
        StreamLine(
            request = ContentCase.DOWNLOAD_FILE,
            cancel = ContentCase.CANCEL_DOWNLOAD,
            maxOpen = FileLimits.MAX_OPEN,
            id = { if (it.hasDownloadFile()) it.downloadFile.id else it.cancelDownload.id },
            isUrgent = { it.downloadFile.urgent },
            answer = ::send,
        ),
    )

    /** Only during a transfer: a phone that never sleeps is soon empty. */
    override suspend fun run() = isSending.collectLatest { if (it) stayAwake() }

    private fun send(request: PeerMessage): Flow<PeerMessage> = read(request.downloadFile)
        .onStart { open.update { it + 1 } }
        .onCompletion { open.update { it - 1 } }

    private companion object {
        const val SENDING_LINGER_MILLIS = 1_000L
    }
}

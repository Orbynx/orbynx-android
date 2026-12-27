package com.orbynx.orbynx_android.mirroring

import com.google.protobuf.ByteString
import com.orbynx.orbynx_android.communication.MirrorLimits
import com.orbynx.orbynx_android.communication.mirrorEndedMessage
import com.orbynx.orbynx_android.communication.mirrorFrameMessages
import com.orbynx.orbynx_android.devices.session.MirrorRequest
import com.orbynx.protocol.MirrorEnded.Reason
import com.orbynx.protocol.MirrorVideoKt.cutout
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.mirrorVideo
import com.orbynx.protocol.peerMessage
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first

/**
 * Shows this phone's screen on one Mac at a time.
 *
 * - The phone's user is asked each time, by [ask]. Nothing is recorded before.
 * - At most [MAX_ON_THE_WAY] frames are on their way. If the network is slower,
 *   the encoder waits, and the screen skips frames. So the Mac never shows an
 *   old picture, and nothing piles up in memory.
 * - Never log or save a frame: it can show anything.
 */
class PhoneMirror(
    /** Asks the user whether the Mac with this name may see the screen. Fails with [ScreenUnavailable]. */
    private val ask: suspend (mac: String) -> ScreenSource,
) {
    private val isBusy = AtomicBoolean()

    @Volatile private var screen: ScreenSource? = null

    private val _watcher = MutableStateFlow<String?>(null)
    /** The name of the Mac that sees the screen now. */
    val watcher: StateFlow<String?> = _watcher.asStateFlow()

    /** The screen that a Mac sees. */
    class Shown(val request: MirrorRequest, /** Of the video. */ val size: PixelSize)

    private val _shown = MutableStateFlow<Shown?>(null)
    /** From the first [ScreenVideo.Format] until the end. Another one after the phone was turned. */
    val shown: StateFlow<Shown?> = _shown.asStateFlow()

    /** The phone's user ends it. Does nothing if no Mac sees the screen. */
    fun stop() {
        screen?.stop()
    }

    /**
     * The whole answer to a Mac. It never fails, and cancelling it ends the recording.
     *
     * It has a channel, because the recording can end while a frame waits to be
     * sent. A plain flow may not say anything after that, not even why it ended.
     */
    fun show(request: MirrorRequest): Flow<PeerMessage> = channelFlow {
        if (!isBusy.compareAndSet(false, true)) return@channelFlow send(mirrorEndedMessage(request.id, Reason.REASON_BUSY))
        val end = try {
            record(request)
        } catch (e: ScreenUnavailable) {
            e.reason
        } finally {
            isBusy.set(false)
        }
        send(mirrorEndedMessage(request.id, end))
    }.buffer(Channel.RENDEZVOUS) // Otherwise frames would wait in the channel.

    /** Only an error ends it. */
    private suspend fun SendChannel<PeerMessage>.record(request: MirrorRequest): Nothing {
        val source = ask(request.mac)
        try {
            screen = source
            _watcher.value = request.mac
            var number = 0
            while (true) {
                val before = number
                // The Mac's complaint about a frame from before the last start is out of date.
                val isCurrent = { request.received.value.run { !needsKey || this.number <= before } }
                source.video(isCurrent).collect { video ->
                    when (video) {
                        is ScreenVideo.Format -> {
                            _shown.value = Shown(request, video.size)
                            send(formatMessage(request.id, video))
                        }
                        is ScreenVideo.Frame -> {
                            if (video.content.size !in 1..MirrorLimits.MAX_FRAME_BYTES) throw ScreenUnavailable(Reason.REASON_FAILED)
                            number += 1
                            mirrorFrameMessages(request.id, number, video.isKey, video.content).forEach { send(it) }
                            request.received.first { it.number > number - MAX_ON_THE_WAY }
                        }
                    }
                }
            }
        } finally {
            _watcher.value = null
            _shown.value = null
            screen = null
            source.close()
        }
    }

    private fun formatMessage(request: Int, format: ScreenVideo.Format) = peerMessage {
        mirrorVideo = mirrorVideo {
            id = request
            width = format.size.width
            height = format.size.height
            parameters = ByteString.copyFrom(format.parameters)
            cornerRadius = format.cornerRadius.coerceIn(0, minOf(format.size.width, format.size.height) / 2)
            cutouts += format.cutouts.take(MirrorLimits.MAX_CUTOUTS).map {
                cutout {
                    left = it.left
                    top = it.top
                    width = it.width
                    height = it.height
                }
            }
        }
    }

    companion object {
        /** Eight frames are 130 ms at full speed: more than an answer takes on a local network. */
        const val MAX_ON_THE_WAY = 8
    }
}

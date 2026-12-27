package com.orbynx.orbynx_android.mirroring

import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.RoundedCorner
import android.view.Surface
import com.orbynx.protocol.MirrorEnded.Reason
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Records the screen with [MediaProjection] and compresses it with [MediaCodec].
 * The frames go from the GPU to the video encoder without a copy: the system
 * draws the screen into the encoder's own surface.
 *
 * A projection can have only one virtual display. So each new encoder, for
 * example after the phone was turned, gives that one its surface.
 */
class ScreenCapture(
    context: Context,
    private val projection: MediaProjection,
    /** Called once, after the recording ended. */
    private val onClosed: () -> Unit,
) : ScreenSource {
    private val screen = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val mainThread = Handler(Looper.getMainLooper())
    private var display: VirtualDisplay? = null

    /** The user or the system ended it, for example by locking the phone. */
    @Volatile private var isOver = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            isOver = true
        }
    }

    init {
        // Android 14 and later need it before the virtual display.
        projection.registerCallback(callback, mainThread)
    }

    /** What makes the video start over when it changes. */
    private data class Shape(val size: PixelSize, val rotation: Int, val density: Int)

    @Suppress("DEPRECATION") // What replaces it needs a window. This is the whole screen, as it is turned now.
    private fun shape(): Shape {
        val metrics = DisplayMetrics().also(screen::getRealMetrics)
        return Shape(PixelSize(metrics.widthPixels, metrics.heightPixels), screen.rotation, metrics.densityDpi)
    }

    override fun video(isCurrent: () -> Boolean): Flow<ScreenVideo> = flow { encode(isCurrent) }
        .flowOn(Dispatchers.IO)
        // Otherwise a second of old frames would wait here for a slow network.
        .buffer(Channel.RENDEZVOUS)
        // Only what fails above: never the collector, and never a cancellation.
        .catch { throw it as? ScreenUnavailable ?: ScreenUnavailable(if (isOver) Reason.REASON_STOPPED else Reason.REASON_FAILED, it) }

    private suspend fun FlowCollector<ScreenVideo>.encode(isCurrent: () -> Boolean) {
        val shape = shape()
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val can = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                ?: throw ScreenUnavailable(Reason.REASON_FAILED)
            val size = videoSize(shape.size, PixelSize(can.widthAlignment, can.heightAlignment)) { can.isSizeSupported(it.width, it.height) }
                ?: throw ScreenUnavailable(Reason.REASON_FAILED)
            codec.configure(format(size, can.bitrateRange.clamp(bitRate(size))), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            try {
                codec.start()
                show(size, shape.density, surface)
                while (isCurrent() && shape() == shape) next(codec, shape.size, size)
            } finally {
                display?.surface = null
                surface.release()
            }
        } finally {
            codec.release()
        }
    }

    private fun format(size: PixelSize, bitRate: Int) =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAMES_PER_SECOND)
            // A screen with 120 Hz would send twice as much.
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, FRAMES_PER_SECOND.toFloat())
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEY_FRAME_SECONDS)
            // A screen where nothing moves has no new frames. Repeated ones, which are tiny, make it sharp after a
            // movement, and push out a frame that some encoders hold back until the next one.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_AFTER_MICROS)
            // Each frame leaves at once.
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            // The Mac reads them from the video. Otherwise it would guess, and the colors would be a little off.
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        }

    private fun show(size: PixelSize, density: Int, surface: Surface) {
        display?.apply {
            resize(size.width, size.height, density)
            this.surface = surface
            return
        }
        display = projection.createVirtualDisplay(
            "Orbynx", size.width, size.height, density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, mainThread,
        )
    }

    /** Sends what the encoder has next, or nothing after a short while. */
    private suspend fun FlowCollector<ScreenVideo>.next(codec: MediaCodec, screenSize: PixelSize, size: PixelSize) {
        currentCoroutineContext().ensureActive()
        if (isOver) throw ScreenUnavailable(Reason.REASON_STOPPED)
        val info = MediaCodec.BufferInfo()
        val index = codec.dequeueOutputBuffer(info, WAIT_MICROS)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            val format = codec.outputFormat
            val parameters = listOfNotNull(format.getByteBuffer("csd-0"), format.getByteBuffer("csd-1"))
            emit(ScreenVideo.Format(size, parameters.map { it.bytes() }.reduce(ByteArray::plus), cornerRadius(screenSize, size), cutouts(screenSize, size)))
        }
        if (index < 0) return
        // The parameter sets come as a frame of their own too.
        val isFrame = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
        val content = if (isFrame) codec.getOutputBuffer(index)?.apply { limit(info.offset + info.size).position(info.offset) }?.bytes() else null
        codec.releaseOutputBuffer(index, false)
        if (content != null) emit(ScreenVideo.Frame(content, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0))
    }

    private fun ByteBuffer.bytes() = ByteArray(remaining()).also(::get)

    private fun cornerRadius(from: PixelSize, to: PixelSize): Int =
        (screen.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0) * to.width / from.width

    private fun cutouts(from: PixelSize, to: PixelSize): List<PixelRect> {
        val cutout = screen.cutout ?: return emptyList()
        val outline = cutout.cutoutPath ?: return emptyList()
        // One rectangle for each side of the screen. The path has the holes of all sides.
        return cutout.boundingRects.filterNot(Rect::isEmpty).mapNotNull { side ->
            val hole = Path().apply { addRect(RectF(side), Path.Direction.CW) }
            hole.op(outline, Path.Op.INTERSECT)
            val area = RectF().also { @Suppress("DEPRECATION") hole.computeBounds(it, true) }
            val pixels = PixelRect(area.left.toInt(), area.top.toInt(), area.right.toInt(), area.bottom.toInt())
            visibleHole(pixels, from).scaled(from, to)
        }
    }

    override fun stop() {
        isOver = true
    }

    override fun close() {
        display?.release()
        projection.unregisterCallback(callback)
        projection.stop()
        onClosed()
    }

    private companion object {
        /** How long to wait for a frame before looking whether the screen was turned. */
        const val WAIT_MICROS = 50_000L
        const val REPEAT_AFTER_MICROS = 100_000L
        const val KEY_FRAME_SECONDS = 10
    }
}

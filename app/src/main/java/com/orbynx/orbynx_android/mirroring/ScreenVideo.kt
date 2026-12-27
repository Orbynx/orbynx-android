package com.orbynx.orbynx_android.mirroring

import com.orbynx.orbynx_android.communication.MirrorLimits
import com.orbynx.protocol.MirrorEnded
import kotlinx.coroutines.flow.Flow

/** The phone's screen, which its user allowed to record once. */
interface ScreenSource : AutoCloseable {
    /**
     * Records until the video must start over: the screen has another shape now,
     * or [isCurrent] is `false`. Collect it again then. It starts with a
     * [ScreenVideo.Format] and a key frame.
     *
     * While its collector is busy, the encoder waits, and the screen skips frames
     * instead of queueing them.
     *
     * @throws ScreenUnavailable when the recording is over.
     */
    fun video(isCurrent: () -> Boolean): Flow<ScreenVideo>

    /** The phone's user wants to end it: [video] fails with `REASON_STOPPED`. */
    fun stop()
}

/** Why there is no video, or no more. */
class ScreenUnavailable(val reason: MirrorEnded.Reason, cause: Throwable? = null) : Exception(reason.name, cause)

sealed interface ScreenVideo {
    /** What the next frames look like. */
    class Format(
        val size: PixelSize,
        /** The parameter sets of H.264, with start codes. */
        val parameters: ByteArray,
        /** In pixels of the video, like [cutouts]. */
        val cornerRadius: Int,
        val cutouts: List<PixelRect>,
    ) : ScreenVideo

    /** H.264, with start codes. */
    class Frame(val content: ByteArray, val isKey: Boolean) : ScreenVideo
}

data class PixelSize(val width: Int, val height: Int)

data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * The size of the video for a screen: as sharp as the encoder allows, but no
 * larger than the screen, and with its proportions. `null` if the encoder can't
 * do any.
 *
 * @param multiple the encoder needs a width and height that are multiples of these.
 */
internal fun videoSize(screen: PixelSize, multiple: PixelSize, isSupported: (PixelSize) -> Boolean): PixelSize? {
    val longSide = maxOf(screen.width, screen.height)
    fun side(length: Int, limit: Int, multiple: Int): Int {
        // The contract wants even numbers, also if the encoder doesn't.
        val step = if (multiple % 2 == 0) multiple else multiple * 2
        return maxOf(step, (length.toLong() * limit / longSide).toInt() / step * step)
    }
    return LONG_SIDES.map { minOf(it, longSide) }.distinct()
        .map { PixelSize(side(screen.width, it, multiple.width), side(screen.height, it, multiple.height)) }
        .firstOrNull { it.width in MirrorLimits.PIXELS && it.height in MirrorLimits.PIXELS && isSupported(it) }
}

/** The first is sharper than the picture on the Mac, which is rarely higher than its window. */
private val LONG_SIDES = listOf(1_920, 1_600, 1_280, 960, 640)

/** Enough for sharp text while scrolling, and little for a local network. */
internal fun bitRate(size: PixelSize): Int = (size.width * size.height * FRAMES_PER_SECOND / 10).coerceIn(2_000_000, 12_000_000)

internal const val FRAMES_PER_SECOND = 60

/**
 * What to draw for a hole in the screen. Many phones describe a round camera
 * with everything between it and the edge, although pixels are lit there. So a
 * hole that is deeper than wide becomes a circle at its far end. A notch is wider than deep, and stays.
 */
internal fun visibleHole(area: PixelRect, screen: PixelSize): PixelRect = when {
    area.height > area.width && area.top <= 0 -> area.copy(top = area.bottom - area.width)
    area.height > area.width && area.bottom >= screen.height -> area.copy(bottom = area.top + area.width)
    area.width > area.height && area.left <= 0 -> area.copy(left = area.right - area.height)
    area.width > area.height && area.right >= screen.width -> area.copy(right = area.left + area.height)
    else -> area
}

/** From pixels of the screen to pixels of the video. `null` if nothing is left of it. */
internal fun PixelRect.scaled(from: PixelSize, to: PixelSize): PixelRect? {
    fun x(value: Int) = (value.toLong() * to.width / from.width).toInt().coerceIn(0, to.width)
    fun y(value: Int) = (value.toLong() * to.height / from.height).toInt().coerceIn(0, to.height)
    return PixelRect(x(left), y(top), x(right), y(bottom)).takeIf { it.width > 0 && it.height > 0 }
}

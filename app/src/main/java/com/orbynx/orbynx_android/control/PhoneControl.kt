package com.orbynx.orbynx_android.control

import com.orbynx.orbynx_android.mirroring.PixelSize
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.PressKey
import com.orbynx.protocol.TouchScreen
import com.orbynx.protocol.TouchScreen.Phase
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * A place on the phone's screen, in whole pixels: a movement must start exactly
 * where the last one ended, or Android gives up the finger.
 */
data class ScreenPoint(val x: Int, val y: Int)

/** What touches and types on this phone. Every function can be called from any thread, and none fails. */
interface ControlTarget {
    /** As the phone is turned now. */
    val screenSize: PixelSize

    /**
     * Moves one finger along [points] in [millis], and returns when it is there.
     *
     * @param begins puts it down at the first point. Otherwise that is where it is already.
     * @param continues leaves it down at the end.
     * @return `false` if the finger is up now, although it should not be: the phone's user touched the screen.
     */
    suspend fun stroke(points: List<ScreenPoint>, millis: Long, begins: Boolean, continues: Boolean): Boolean

    suspend fun press(key: PressKey.Key)

    suspend fun type(text: String)

    /**
     * Keeps the screen on until cancelled, and with it this phone unlocked. It
     * gets dark while nobody touches the phone itself. What a Mac shows doesn't.
     */
    suspend fun keepUnlocked()

    /** Turns off the switch in the accessibility settings. Only the phone's user can turn it on again. */
    fun turnOff()
}

/**
 * Lets a Mac touch and type on this phone, once the phone's user turned that on
 * in the system settings.
 *
 * - It only carries out what a Mac's user does, one after the other. Whether that
 *   Mac may do it is decided by who calls [handle].
 * - Never log what is typed: it can be a password.
 */
class PhoneControl {
    private sealed interface Input {
        class Touch(val touch: TouchScreen, val video: PixelSize) : Input
        class Key(val key: PressKey.Key) : Input
        class Text(val text: String) : Input
        /** Nobody controls the phone any more. */
        data object Release : Input
    }

    private val target = MutableStateFlow<ControlTarget?>(null)

    /** Whether this phone's user allows it. */
    val isAllowed: Flow<Boolean> = target.map { it != null }.distinctUntilChanged()

    val isAllowedNow: Boolean get() = target.value != null

    private val inputs = Channel<Input>(Channel.BUFFERED)

    /** The system started what controls the phone. */
    fun connected(target: ControlTarget) {
        this.target.value = target
    }

    /** Does nothing if another one has replaced it. */
    fun disconnected(target: ControlTarget) {
        this.target.compareAndSet(target, null)
    }

    /** Takes back what the phone's user allowed. Returns whether it was allowed. */
    fun turnOff(): Boolean = target.value?.turnOff() != null

    /**
     * Adds what a Mac's user did. Waits while there is much to do.
     *
     * @param message valid: a `touch_screen`, `press_key` or `type_text`.
     * @param video the size of the video that the phone sends now.
     */
    suspend fun handle(message: PeerMessage, video: PixelSize) {
        when (message.contentCase) {
            ContentCase.TOUCH_SCREEN -> inputs.send(Input.Touch(message.touchScreen, video))
            ContentCase.PRESS_KEY -> inputs.send(Input.Key(message.pressKey.key))
            ContentCase.TYPE_TEXT -> inputs.send(Input.Text(message.typeText.text))
            else -> Unit
        }
    }

    /** Keeps this phone unlocked until cancelled, whenever its user allows the control. See [StayUnlocked]. */
    suspend fun keepUnlocked(): Unit = target.collectLatest { it?.keepUnlocked() }

    /** Lifts the finger, if it is down. */
    suspend fun release() = inputs.send(Input.Release)

    /** Carries out everything, until cancelled. */
    suspend fun run() {
        var next: Input? = null
        while (true) {
            val input = next ?: inputs.receive()
            next = null
            if (input is Input.Touch) {
                if (input.touch.phase == Phase.PHASE_DOWN) next = follow(input)
            } else {
                perform(input)
            }
        }
    }

    private suspend fun perform(input: Input) {
        when (input) {
            is Input.Key -> target.value?.press(input.key)
            is Input.Text -> target.value?.type(input.text)
            else -> Unit
        }
    }

    /**
     * One finger, from down to up. While it moves, more arrives. All of that is
     * the next movement, so the finger never falls behind.
     *
     * @return what came next, if it has to be done yet.
     */
    private suspend fun follow(down: Input.Touch): Input? {
        val target = target.value ?: return null
        var place = target.place(down) ?: return null
        var time = down.touch.time
        var isDown = target.stroke(listOf(place), 1, begins = true, continues = true)

        suspend fun lift() {
            if (isDown) target.stroke(listOf(place), 1, begins = false, continues = false)
        }

        var waiting: Input? = null
        while (true) {
            var input = waiting ?: inputs.receive()
            waiting = null
            if (input is Input.Key || input is Input.Text) {
                perform(input)
                continue
            }
            if (input !is Input.Touch || input.touch.phase == Phase.PHASE_DOWN) {
                // The end of this finger got lost, or the screen isn't shown any more.
                lift()
                return input
            }
            val points = mutableListOf(place)
            while (true) {
                val point = target.place(input as Input.Touch)
                if (point == null) {
                    // The phone was turned. This finger belongs to what was there before.
                    lift()
                    isDown = false
                } else {
                    points += point
                }
                if (input.touch.phase == Phase.PHASE_UP) break
                val more = inputs.tryReceive().getOrNull() ?: break
                if (more !is Input.Touch || more.touch.phase == Phase.PHASE_DOWN) {
                    waiting = more
                    break
                }
                input = more
            }
            val last = (input as Input.Touch).touch
            val isUp = last.phase == Phase.PHASE_UP
            if (isDown) isDown = target.stroke(points, moveMillis(last.time - time), begins = false, continues = !isUp)
            place = points.last()
            time = last.time
            if (isUp) return null
        }
    }

    /** `null` if the Mac's user saw a screen of another shape. */
    private fun ControlTarget.place(input: Input.Touch): ScreenPoint? {
        val touch = input.touch
        if (touch.width != input.video.width || touch.height != input.video.height) return null
        val screen = screenSize
        if ((screen.width > screen.height) != (touch.width > touch.height)) return null
        // The middle of the pixel.
        return ScreenPoint((2 * touch.x + 1) * screen.width / (2 * touch.width), (2 * touch.y + 1) * screen.height / (2 * touch.height))
    }

    internal companion object {
        /**
         * Half of the time that the Mac's user took. The system needs some time
         * for each movement, so the finger would come later and later otherwise.
         */
        fun moveMillis(elapsed: Long): Long = (elapsed / 2).coerceIn(1, 24)
    }
}

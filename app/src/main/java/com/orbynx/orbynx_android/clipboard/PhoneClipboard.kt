package com.orbynx.orbynx_android.clipboard

import com.orbynx.orbynx_android.communication.clipboardStateMessage
import com.orbynx.orbynx_android.communication.clipboardTextMessage
import com.orbynx.protocol.PeerMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge

/** What the clipboard has now. Not a data class: its text must not end up in a log. */
class Clip(
    /** When it was copied, by this phone's clock. It tells two copies of the same text apart. */
    val time: Long,
    /** `null` if it isn't text, or if it must stay on this phone. */
    val text: String?,
)

/** What can read the clipboard while another app is in front. */
interface ClipboardReader {
    /** Never fails. `null` if it can't be read now, or if it is empty. */
    suspend fun read(): Clip?

    /** Turns off the switch in the accessibility settings. Only the phone's user can turn it on again. */
    fun turnOff()
}

/**
 * Tells Macs what is copied on this phone, once the phone's user turned that on
 * in the system settings.
 *
 * - Android doesn't tell an app in the background that something was copied.
 *   [ClipboardWatchService] notices it, and calls [look].
 * - It reads the clipboard only while a Mac wants to know.
 * - Never log what was copied.
 */
class PhoneClipboard(
    /** Whether the screen is on and not locked. Android gives a locked phone's clipboard to nobody. */
    private val isUnlocked: Flow<Boolean>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val reader = MutableStateFlow<ClipboardReader?>(null)

    /** Whether this phone's user allows it. */
    val isAllowed: Flow<Boolean> = reader.map { it != null }.distinctUntilChanged()

    val isAllowedNow: Boolean get() = reader.value != null

    /** Several at once are one. */
    private val looks = Channel<Boolean>(Channel.CONFLATED)

    /** `null` until it was read, and while no Mac wants it. */
    private val last = MutableStateFlow<Clip?>(null)

    /** The system started what reads the clipboard. */
    fun connected(reader: ClipboardReader) {
        this.reader.value = reader
    }

    /** Does nothing if another one has replaced it. */
    fun disconnected(reader: ClipboardReader) {
        this.reader.compareAndSet(reader, null)
    }

    /** Takes back what the phone's user allowed. Returns whether it was allowed. */
    fun turnOff(): Boolean = reader.value?.turnOff() != null

    /**
     * Something was probably copied.
     *
     * @param isLikely `false` for a weak sign, such as a closed dialog. Then it looks only once,
     * because each look takes the focus from the app in front for a moment.
     */
    fun look(isLikely: Boolean = true) {
        looks.trySend(isLikely)
    }

    /** What one Mac gets: whether it is allowed, the last text, and each new one. Needs [run]. */
    fun updates(): Flow<PeerMessage> = merge(
        isAllowed.map(::clipboardStateMessage),
        last.filterNotNull().mapNotNull { clip ->
            clip.text?.takeIf { it.isNotBlank() }?.let { clipboardTextMessage(clip.time, it, (now() - clip.time) / 1_000) }
        },
    )

    /** Reads what is copied while a Mac wants it, until cancelled. */
    suspend fun run() {
        val isWanted = last.subscriptionCount.map { it > 0 }.distinctUntilChanged()
        combine(isWanted, reader) { wanted, reader -> reader.takeIf { wanted } }.distinctUntilChanged().collectLatest { reader ->
            last.value = null
            if (reader != null) follow(reader)
        }
    }

    private suspend fun follow(reader: ClipboardReader) {
        isUnlocked.first { it }
        // What was copied while no Mac was there.
        looks.tryReceive()
        reader.read()?.let { last.value = it }
        for (isLikely in looks) {
            // Some apps copy a moment after the tap, or show a message first.
            for (pause in if (isLikely) PAUSES else PAUSES.take(1)) {
                delay(pause)
                val clip = reader.read() ?: continue
                if (clip.time == last.value?.time) continue
                last.value = clip
                break
            }
        }
    }

    internal companion object {
        val PAUSES = listOf(250L, 750L)
    }
}

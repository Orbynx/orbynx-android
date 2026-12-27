package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.PageRequest

/** Where something belongs in a list by time. Written as text, it is the cursor of a page. */
internal data class TimePosition(/** Unix milliseconds. */ val time: Long, val id: Long) : Comparable<TimePosition> {
    override fun compareTo(other: TimePosition) = compareValuesBy(this, other, { it.time }, { it.id })
    override fun toString() = "$time:$id"

    companion object {
        fun parse(text: String): TimePosition? {
            val time = text.substringBefore(':', "").toLongOrNull() ?: return null
            return TimePosition(time, text.substringAfter(':').toLongOrNull() ?: return null)
        }
    }
}

/**
 * What comes after the page before, in a list with the newest first. `null` for
 * a cursor that this phone never sent. By position, not by number: a new item
 * comes first and moves all others.
 */
internal fun <T> List<T>.after(request: PageRequest, position: (T) -> TimePosition): List<T>? {
    val last = TimePosition.parse(request.cursorOrNull ?: return this) ?: return null
    return filter { position(it) < last }
}

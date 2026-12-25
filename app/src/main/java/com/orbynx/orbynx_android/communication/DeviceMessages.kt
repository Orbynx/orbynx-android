package com.orbynx.orbynx_android.communication

import com.orbynx.protocol.DeviceDescription
import java.text.BreakIterator

/** The rules for what a device says about itself. Both apps check them. */
object DeviceRules {
    /** Longest accepted name, model or operating system, in characters as a person counts them. */
    const val MAX_TEXT_LENGTH = 100

    private val ID = Regex("[A-Za-z0-9._-]{1,128}")

    /** Control characters and invisible formatting, which could hide or reorder text on screen. */
    fun isControl(codePoint: Int): Boolean =
        Character.getType(codePoint).toByte().let { it == Character.CONTROL || it == Character.FORMAT }

    internal fun isValidId(id: String) = ID.matches(id)

    internal fun isValidText(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.isNotEmpty() && trimmed.codePoints().noneMatch(::isControl) && characterCount(trimmed) <= MAX_TEXT_LENGTH
    }

    /** An emoji counts as one, as it does on the Mac. */
    private fun characterCount(text: String): Int {
        val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
        return generateSequence { characters.next().takeIf { it != BreakIterator.DONE } }.count()
    }
}

/** Whether every field follows the [DeviceRules]. Until then, nothing in it can be used. */
fun DeviceDescription.isValid(expectedKind: DeviceDescription.Kind): Boolean =
    DeviceRules.isValidId(id) && kind == expectedKind && listOf(name, model, os).all(DeviceRules::isValidText)

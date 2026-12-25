package com.orbynx.orbynx_android.shared

/**
 * [text] as it can be shown safely, at most [maxLength] characters. It can come
 * from anyone who writes to this phone, so nothing may hide text or turn its
 * direction. Line breaks stay, and so does what joins emoji (U+200D).
 */
internal fun printable(text: CharSequence?, maxLength: Int): String {
    val clean = StringBuilder()
    text.toString().takeIf { text != null }.orEmpty().codePoints().forEach { character ->
        when {
            character == '\n'.code || character == 0x2028 || character == 0x2029 -> clean.append('\n')
            character == '\t'.code -> clean.append(' ')
            Character.getType(character) == Character.CONTROL.toInt() -> Unit
            // Half of a character. It can't be sent.
            Character.getType(character) == Character.SURROGATE.toInt() -> Unit
            character == 0x200E || character == 0x200F || character == 0x061C || character in 0x202A..0x202E || character in 0x2066..0x2069 -> Unit
            else -> clean.appendCodePoint(character)
        }
    }
    val trimmed = clean.trim()
    val end = Character.offsetByCodePoints(trimmed, 0, minOf(maxLength, Character.codePointCount(trimmed, 0, trimmed.length)))
    return trimmed.substring(0, end).trim()
}

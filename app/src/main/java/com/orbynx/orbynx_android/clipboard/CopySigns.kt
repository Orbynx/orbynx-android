package com.orbynx.orbynx_android.clipboard

/**
 * Recognizes that someone probably copied something: a button that says so was
 * tapped, or a message says so. It doesn't have to be sure, because the
 * clipboard tells whether it is new.
 */
class CopySigns(
    /** The system's word on the button, in the phone's language. */
    copy: String,
    cut: String,
    /** What the system says after something was copied, if it is known. */
    messages: List<String> = emptyList(),
) {
    // "copied" is for the messages of apps. Those in other languages are missed, but not their buttons.
    private val parts = (listOf(copy, "copied") + messages).filter { it.isNotBlank() }
    private val cut = cut.takeIf { it.isNotBlank() }

    /** @param texts of a tapped button, or of a message. Never kept. */
    fun isCopy(texts: List<CharSequence?>): Boolean = texts.any { text ->
        // A longer one is something to read, such as a whole message that was tapped.
        text != null && text.length <= MAX_LENGTH &&
            (parts.any { text.contains(it, ignoreCase = true) } || cut.contentEquals(text.trim(), ignoreCase = true))
    }

    private companion object {
        const val MAX_LENGTH = 80
    }
}

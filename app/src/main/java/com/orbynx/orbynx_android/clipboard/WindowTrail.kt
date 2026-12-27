package com.orbynx.orbynx_android.clipboard

/**
 * Notices that a dialog or menu was closed, because an earlier window of the same
 * app is in front again.
 *
 * Android tells nobody about a tap that closes the dialog it is in: the button is
 * gone before the tap is reported. "Copy link" is often such a button. So a dialog
 * that closes is the only sign of those copies.
 *
 * It knows windows only by the names of their classes, never by their text.
 */
class WindowTrail {
    private var app = ""

    /** The windows of [app] that led to the one in front, which is the last. */
    private val windows = ArrayDeque<String>()

    /** @return whether [window] was in front before, and what was opened from it is closed. */
    fun isBack(app: String, window: String): Boolean {
        if (app != this.app) {
            this.app = app
            windows.clear()
        }
        val position = windows.indexOf(window)
        if (position < 0) {
            windows.addLast(window)
            if (windows.size > MAX_WINDOWS) windows.removeFirst()
            return false
        }
        val isBack = position < windows.lastIndex
        while (windows.lastIndex > position) windows.removeLast()
        return isBack
    }

    private companion object {
        const val MAX_WINDOWS = 16
    }
}

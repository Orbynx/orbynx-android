package com.orbynx.orbynx_android.files.mac

/** How fast bytes arrive, a few times a second: that is enough for the eyes. */
internal class Pace(private val nowMillis: () -> Long) {
    private var at = nowMillis()
    private var bytes = 0L
    private var speed = 0.0
    val bytesPerSecond: Long get() = speed.toLong()

    /** [received] is where it goes on. What came before doesn't count. */
    fun start(received: Long) {
        at = nowMillis()
        bytes = received
    }

    /** @return whether it is time to show it. */
    fun moved(received: Long): Boolean {
        val passed = nowMillis() - at
        if (passed < SHOW_MILLIS) return false
        val latest = (received - bytes) * 1000.0 / passed
        speed = if (speed == 0.0) latest else speed * 0.7 + latest * 0.3
        at += passed
        bytes = received
        return true
    }

    private companion object {
        const val SHOW_MILLIS = 250L
    }
}

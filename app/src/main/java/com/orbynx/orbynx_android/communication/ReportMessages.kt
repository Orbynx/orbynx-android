package com.orbynx.orbynx_android.communication

/** The limits of a report of the screen time. They keep a week well below the largest frame. The Mac checks them. */
object ScreenTimeLimits {
    const val DAYS = 7
    const val MAX_APPS = 12
    const val MAX_NAME_LENGTH = 40
}

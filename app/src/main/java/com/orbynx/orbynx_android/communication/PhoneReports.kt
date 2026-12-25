package com.orbynx.orbynx_android.communication

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What a Mac can subscribe to. The names are a shared contract with the Mac. */
object Topic {
    const val BATTERY = "battery"
    const val SCREEN_TIME = "screenTime"
    const val NOTIFICATIONS = "notifications"
    const val TEXTS = "texts"
}

/** How full this phone's battery is, and what it is doing. */
@Serializable
data class BatteryStatus(
    /** Percent, 0 to 100. */
    val level: Int,
    val state: State,
    /** `null` when nothing is plugged in. */
    val source: Source? = null,
) {
    @Serializable
    enum class State {
        @SerialName("charging") CHARGING,
        @SerialName("discharging") DISCHARGING,
        @SerialName("full") FULL,

        /** Plugged in but not charging, for example at a charge limit. */
        @SerialName("notCharging") NOT_CHARGING,
        @SerialName("unknown") UNKNOWN,
    }

    @Serializable
    enum class Source {
        @SerialName("ac") AC,
        @SerialName("usb") USB,
        @SerialName("wireless") WIRELESS,
        @SerialName("dock") DOCK,
    }
}

/** How long this phone's screen showed apps, by day. */
@Serializable
data class ScreenTime(
    /** Whether the user lets Orbynx read it. Without, [days] is empty. */
    val access: Boolean,
    /** Oldest first, without gaps. The last one is today. */
    val days: List<Day>,
) {
    @Serializable
    data class Day(
        /** In this phone's time zone, such as `2026-12-23`. */
        val date: String,
        /** Two apps side by side count once. */
        val seconds: Int,
        /** Seconds in each hour of the day, from midnight. Always 24. */
        val hours: List<Int>,
        /** The most used apps, longest first. At most [MAX_APPS]. */
        val apps: List<App>,
    )

    @Serializable
    data class App(
        /** The package name. */
        val id: String,
        val name: String,
        val seconds: Int,
    )

    companion object {
        /** These limits keep a week well below the largest frame. The Mac checks them. */
        const val DAYS = 7
        const val MAX_APPS = 12
        const val MAX_NAME_LENGTH = 40
    }
}

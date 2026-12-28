package com.orbynx.orbynx_android.devices

import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.protocol.BatteryStatus
import com.orbynx.protocol.ComputerState
import java.util.Locale
import kotlin.math.roundToInt

// The words and numbers for what a Mac says about itself.

val BatteryStatus.isCharging: Boolean get() = state == BatteryStatus.State.STATE_CHARGING
val BatteryStatus.isPluggedIn: Boolean get() = source != BatteryStatus.Source.SOURCE_UNSPECIFIED && source != BatteryStatus.Source.UNRECOGNIZED

/** It needs power soon. */
val BatteryStatus.isLow: Boolean get() = level <= 20 && !isPluggedIn

val BatteryStatus.words: String
    get() = when {
        state == BatteryStatus.State.STATE_FULL -> "Fully charged"
        isCharging -> "Charging"
        isPluggedIn -> "Plugged in"
        isLow -> "Low, on battery"
        else -> "On battery"
    }

/** 0 to 1, or 0 if it is unknown. */
fun fraction(part: Long, whole: Long): Float = if (whole > 0) (part.toDouble() / whole).toFloat().coerceIn(0f, 1f) else 0f

val ComputerState.storageUsed: Long get() = storageSize - storageFree

/** Less than a tenth is free. */
val ComputerState.isAlmostFull: Boolean get() = storageSize > 0 && storageFree < storageSize / 10

/** As macOS counts files and disks: 1 GB has 1000 MB. */
fun fileSize(bytes: Long, locale: Locale = Locale.getDefault()): String = size(bytes, 1000.0, locale)

/** As everyone counts memory: 1 GB has 1024 MB. */
fun memorySize(bytes: Long, locale: Locale = Locale.getDefault()): String = size(bytes, 1024.0, locale)

private fun size(bytes: Long, step: Double, locale: Locale): String {
    var value = bytes.toDouble()
    var unit = 0
    // What would be rounded to a whole step belongs to the next unit.
    while (value >= step - 0.5 && unit < UNITS.lastIndex) {
        value /= step
        unit += 1
    }
    val rounded = (value * 10).roundToInt() / 10.0
    val digits = if (unit == 0 || value >= 100 || rounded == rounded.toInt().toDouble()) 0 else 1
    return String.format(locale, "%.${digits}f %s", value, UNITS[unit])
}

private val UNITS = listOf("B", "KB", "MB", "GB", "TB", "PB")

/** "4 d 3 h", "3 h 12 min" or "12 min". */
fun duration(seconds: Long): String {
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24
    return when {
        days > 0 -> if (hours % 24 > 0) "$days d ${hours % 24} h" else "$days d"
        hours > 0 -> if (minutes % 60 > 0) "$hours h ${minutes % 60} min" else "$hours h"
        else -> "$minutes min"
    }
}

/** What people call it, such as "MacBook Pro (14-inch, 2024)". Without it, the name that Apple uses inside. */
fun productName(mac: TrustedMac, state: ComputerState?): String = state?.product?.ifBlank { null } ?: mac.model

/** Whether it is drawn as a laptop. Most are, so that is also the guess before it said anything. */
fun isPortable(mac: TrustedMac, state: ComputerState?): Boolean {
    val name = "${state?.product.orEmpty()} ${mac.model} ${mac.name}"
    return when {
        name.contains("MacBook", ignoreCase = true) -> true
        listOf("iMac", "Mac mini", "Mac Studio", "Mac Pro", "Macmini", "MacPro").any { name.contains(it, ignoreCase = true) } -> false
        else -> state == null || !state.access || state.hasBattery()
    }
}

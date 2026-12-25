package com.orbynx.orbynx_android.devices.monitoring

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.orbynx.protocol.BatteryStatus
import com.orbynx.protocol.BatteryStatus.Source
import com.orbynx.protocol.BatteryStatus.State
import com.orbynx.protocol.batteryStatus
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * This phone's battery: now, and whenever the level, the state or the power
 * source changes. The system only allows listening for it while the app runs.
 */
fun Context.batteryStatus(): Flow<BatteryStatus> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            batteryStatus(
                level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
                status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
                plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
            )?.let { trySend(it) }
        }
    }
    // Sticky, so the current value comes at once.
    registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
    awaitClose { unregisterReceiver(receiver) }
}.conflate().distinctUntilChanged() // The system also reports every change of voltage and temperature.

/** From the extras of `ACTION_BATTERY_CHANGED`, or `null` if the level is unknown. */
internal fun batteryStatus(level: Int, scale: Int, status: Int, plugged: Int): BatteryStatus? {
    if (scale <= 0 || level !in 0..scale) return null
    val percent = level * 100 / scale
    return batteryStatus {
        this.level = percent
        state = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> State.STATE_CHARGING
            BatteryManager.BATTERY_STATUS_DISCHARGING -> State.STATE_DISCHARGING
            BatteryManager.BATTERY_STATUS_FULL -> State.STATE_FULL
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> State.STATE_NOT_CHARGING
            else -> State.STATE_UNSPECIFIED
        }
        source = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> Source.SOURCE_AC
            BatteryManager.BATTERY_PLUGGED_USB -> Source.SOURCE_USB
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> Source.SOURCE_WIRELESS
            BatteryManager.BATTERY_PLUGGED_DOCK -> Source.SOURCE_DOCK
            else -> Source.SOURCE_UNSPECIFIED
        }
    }
}

package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.protocol.BatteryStatus
import com.orbynx.protocol.ScreenTime
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Sends the battery and the screen time to the connected Macs that subscribed to them. */
class ReportService(battery: Flow<BatteryStatus>, screenTime: Flow<ScreenTime>) : MacFeature {
    override val publishers = mapOf(
        Subscribe.Topic.TOPIC_BATTERY to battery.map { peerMessage { this.battery = it } },
        Subscribe.Topic.TOPIC_SCREEN_TIME to screenTime.map { peerMessage { this.screenTime = it } },
    )
}

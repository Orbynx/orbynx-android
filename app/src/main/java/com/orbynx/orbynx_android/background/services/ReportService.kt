package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.Subscribe
import kotlinx.coroutines.flow.Flow

/** Sends the battery and the screen time to the connected Macs that subscribed to them. */
class ReportService(
    private val sessions: MacSessions,
    /** By topic. */
    private val reports: Map<Subscribe.Topic, Flow<PeerMessage>>,
) : BackgroundService {
    override suspend fun run() = sessions.publish(reports)
}

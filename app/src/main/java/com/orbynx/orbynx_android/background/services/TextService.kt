package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.messages.PhoneTexts
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lists this phone's texts and contacts for the connected Macs, tells them when
 * something changed, and sends the texts that their users write.
 */
class TextService(private val sessions: MacSessions, private val texts: PhoneTexts) : BackgroundService {
    override suspend fun run(): Unit = coroutineScope {
        val changes = texts.changes().map { peerMessage { textsChanged = it } }.flowOn(Dispatchers.IO)
        launch { sessions.publish(mapOf(Subscribe.Topic.TOPIC_TEXTS to changes)) }
        sessions.answerTexts(
            list = { withContext(Dispatchers.IO) { texts.answer(it) } },
            markRead = { withContext(Dispatchers.IO) { texts.markRead(it) } },
            send = { withContext(Dispatchers.IO) { texts.send(it) } },
        )
    }
}

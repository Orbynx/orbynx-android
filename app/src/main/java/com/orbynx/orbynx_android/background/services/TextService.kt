package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.communication.TextLimits
import com.orbynx.orbynx_android.communication.isValid
import com.orbynx.orbynx_android.devices.session.AnswerLine
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.devices.session.WhenFull
import com.orbynx.orbynx_android.messages.PhoneTexts
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.Subscribe
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Lists this phone's texts and contacts for the connected Macs, tells them when
 * something changed, and sends the texts that their users write.
 */
class TextService(texts: PhoneTexts) : MacFeature {
    override val publishers = mapOf(
        Subscribe.Topic.TOPIC_TEXTS to texts.changes().map { peerMessage { textsChanged = it } }.flowOn(Dispatchers.IO),
    )

    override val lines = listOf(
        AnswerLine(
            setOf(ContentCase.LIST_CONVERSATIONS, ContentCase.LIST_TEXTS, ContentCase.LIST_CONTACTS),
            WhenFull.DropOldest(),
            isValid = ::hasPage,
        ) { withContext(Dispatchers.IO) { texts.answer(it) } },
        AnswerLine(setOf(ContentCase.MARK_READ), WhenFull.DropOldest(), isValid = { it.markRead.isValid }) {
            withContext(Dispatchers.IO) { texts.markRead(it.markRead) }
            null
        },
        // Apart from the others, because sending can take long.
        AnswerLine(setOf(ContentCase.SEND_TEXT), WhenFull.EndSession(TextLimits.MAX_OPEN), isValid = { it.sendText.isValid }) {
            val result = withContext(Dispatchers.IO) { texts.send(it.sendText) }
            peerMessage { textResult = result }
        },
    )

    private fun hasPage(request: PeerMessage) = when (request.contentCase) {
        ContentCase.LIST_CONVERSATIONS -> request.listConversations.hasPage()
        ContentCase.LIST_TEXTS -> request.listTexts.hasPage()
        else -> request.listContacts.hasPage()
    }
}

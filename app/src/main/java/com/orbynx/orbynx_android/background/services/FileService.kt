package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.AnswerLine
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.devices.session.WhenFull
import com.orbynx.orbynx_android.files.PhoneFiles
import com.orbynx.protocol.PeerMessage.ContentCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lists this phone's folders for the connected Macs that ask for them. */
class FileService(files: PhoneFiles) : MacFeature {
    override val lines = listOf(
        AnswerLine(setOf(ContentCase.LIST_FILES), WhenFull.DropOldest(), isValid = { it.listFiles.hasPage() }) {
            withContext(Dispatchers.IO) { files.list(it.listFiles) }
        },
    )
}

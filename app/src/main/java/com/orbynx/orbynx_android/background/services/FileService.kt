package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.files.PhoneFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lists this phone's folders for the connected Macs that ask for them. */
class FileService(private val sessions: MacSessions, private val files: PhoneFiles) : BackgroundService {
    override suspend fun run() = sessions.answerFiles { withContext(Dispatchers.IO) { files.list(it) } }
}

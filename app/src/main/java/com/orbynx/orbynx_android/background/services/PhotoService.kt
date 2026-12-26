package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.devices.session.MacSessions
import com.orbynx.orbynx_android.photos.PhonePhotos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lists this phone's albums and photos for the connected Macs, and sends small pictures of them. */
class PhotoService(private val sessions: MacSessions, private val photos: PhonePhotos) : BackgroundService {
    override suspend fun run() = sessions.answerPhotos(
        albums = { withContext(Dispatchers.IO) { photos.albums(it) } },
        list = { withContext(Dispatchers.IO) { photos.list(it) } },
        thumbnail = { withContext(Dispatchers.IO) { photos.thumbnail(it) } },
    )
}

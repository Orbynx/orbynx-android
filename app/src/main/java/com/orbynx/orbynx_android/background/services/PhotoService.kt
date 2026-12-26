package com.orbynx.orbynx_android.background.services

import com.orbynx.orbynx_android.communication.PhotoLimits
import com.orbynx.orbynx_android.devices.session.AnswerLine
import com.orbynx.orbynx_android.devices.session.MacFeature
import com.orbynx.orbynx_android.devices.session.WhenFull
import com.orbynx.orbynx_android.photos.PhonePhotos
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.peerMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lists this phone's albums and photos for the connected Macs, and sends small pictures of them. */
class PhotoService(photos: PhonePhotos) : MacFeature {
    override val lines = listOf(
        AnswerLine(setOf(ContentCase.LIST_ALBUMS), WhenFull.DropOldest(), isValid = { it.listAlbums.hasPage() }) {
            withContext(Dispatchers.IO) { photos.albums(it.listAlbums) }
        },
        AnswerLine(setOf(ContentCase.LIST_PHOTOS), WhenFull.DropOldest(), isValid = { it.listPhotos.hasPage() }) {
            withContext(Dispatchers.IO) { photos.list(it.listPhotos) }
        },
        AnswerLine(setOf(ContentCase.LOAD_THUMBNAIL), WhenFull.EndSession(PhotoLimits.MAX_OPEN_THUMBNAILS), workers = 4) {
            val picture = withContext(Dispatchers.IO) { photos.thumbnail(it.loadThumbnail) }
            peerMessage { thumbnail = picture }
        },
    )
}

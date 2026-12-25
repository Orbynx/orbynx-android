package com.orbynx.orbynx_android.photos

import com.orbynx.orbynx_android.communication.MAX_CONTENT_BYTES
import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.PhotoLimits
import com.orbynx.orbynx_android.communication.albumListRequest
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.page
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.orbynx_android.communication.photo
import com.orbynx.orbynx_android.communication.photoListRequest
import com.orbynx.orbynx_android.communication.thumbnail
import com.orbynx.orbynx_android.communication.thumbnailRequest
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.Photo
import com.orbynx.protocol.PhotoAlbum
import com.orbynx.protocol.copy
import com.orbynx.protocol.coverOrNull
import com.orbynx.protocol.peerMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePhotosTest {
    private var isAllowed = true
    private var stored: List<Photo>? = emptyList()
    private var favorites = emptySet<String>()
    private val thumbnails = HashMap<String, ByteArray>()
    private val photos = PhonePhotos({ isAllowed }, { stored?.map { StoredPhoto(it, it.id in favorites) } }, thumbnails::get)

    private fun photo(id: Int, taken: Long = id.toLong(), path: String = "DCIM/$id.jpg") = photo("$id", path, taken, 5)

    private fun list(limit: Int = 100, cursor: String? = null) = photos.list(photoListRequest(7, pageRequest(limit, cursor)))

    private fun page(limit: Int = 100, cursor: String? = null): Page<Photo> =
        list(limit, cursor).photos.also { assertEquals(7, it.id) }.page

    private fun ids(page: Page<Photo>) = page.items.map { it.id.toInt() }

    @Test fun theNewestComeFirst() {
        stored = listOf(photo(1, taken = 50), photo(9, taken = 70), photo(10, taken = 70), photo(2, taken = 60))
        assertEquals("the same second goes by id, as a number", listOf(10, 9, 2, 1), ids(page()))
        assertNull(page().next)
        assertEquals(4, page().total)
    }

    @Test fun thePagesHaveEverythingOnce() {
        stored = (1..25).map { photo(it, taken = it / 4L) }.shuffled()
        val pages = generateSequence(page(limit = 10)) { last -> last.next?.let { page(10, it) } }.toList()
        assertEquals(listOf(10, 10, 5), pages.map { it.items.size })
        assertEquals((25 downTo 1).toList(), pages.flatMap(::ids))
    }

    @Test fun photosThatComeOrGoBetweenTwoPagesMoveNoOthers() {
        stored = (1..6).map(::photo)
        val first = page(limit = 3)
        assertEquals(listOf(6, 5, 4), ids(first))
        stored = (1..8).filter { it != 4 && it != 2 }.map(::photo)
        assertEquals("the last one of the first page is gone too", listOf(3, 1), ids(page(3, first.next)))
    }

    /** Otherwise a photo of today would come after all others, in 1970. */
    @Test fun aPhotoWithoutAUsefulDateGetsTheOneOfItsFile() {
        assertEquals(1_798_000_000, takenSeconds(1_798_000_000_999, 5))
        for (broken in listOf(null, 0, -1, -62_169_984_000_000)) assertEquals("$broken", 1_798_000_000, takenSeconds(broken, 1_798_000_000))
        assertEquals(0, takenSeconds(null, -5))
        assertEquals(PhotoLimits.MAX_TIME, takenSeconds(Long.MAX_VALUE, 5))
    }

    @Test fun aPageFitsInOneFrame() {
        stored = (1..200).map { photo(it, path = "DCIM/" + "é".repeat(250) + "$it.jpg") }
        val page = page(limit = 200)
        assertTrue(page.items.size in 1..199 && page.next != null)
        assertTrue(list(200).serializedSize <= 65_000)
    }

    /** The Mac would end the session for it. */
    @Test fun aStrangePhotoIsLeftOut() {
        val strange = listOf(
            photo(2, path = "DCIM//a.jpg"), photo(3, path = "../a.jpg"), photo(4, path = ""), photo(5, path = "a".repeat(766)),
            photo(6, taken = -1), photo(7, taken = Long.MAX_VALUE), photo(8).copy { size = -1 }, photo(9).copy { width = 0 }, photo(1).copy { id = "" },
            Photo.getDefaultInstance(),
        )
        stored = strange + photo(1)
        assertEquals(listOf(1), ids(page()))
        assertEquals(1, page().total)
    }

    @Test fun saysWhyThereAreNone() {
        for (cursor in listOf("", "x", "x:1", ":1")) {
            assertEquals(cursor, peerMessage { filesFailed = fileListFailure(7, Reason.REASON_UNREADABLE) }, list(cursor = cursor))
        }
        stored = null
        assertEquals(peerMessage { filesFailed = fileListFailure(7, Reason.REASON_UNREADABLE) }, list())
        isAllowed = false
        assertEquals(peerMessage { filesFailed = fileListFailure(7, Reason.REASON_NO_ACCESS) }, list())
    }

    // Albums

    private fun albumPage(limit: Int = 100, cursor: String? = null): Page<PhotoAlbum> =
        photos.albums(albumListRequest(8, pageRequest(limit, cursor))).albums.also { assertEquals(8, it.id) }.page

    private fun photosIn(album: String): List<Int> =
        ids(photos.list(photoListRequest(7, pageRequest(100), album)).photos.page)

    @Test fun theSpecialAlbumsComeFirstThenTheFoldersByName() {
        val paths = listOf(
            "Pictures/Google Photos/1.jpg", "DCIM/2.jpg", "Pictures/Screenshots/3.png", "DCIM/Camera/4.jpg", "Download/5.jpg",
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/6.jpg", "7.jpg", "Pictures/apple/8.jpg",
        )
        stored = paths.mapIndexed { index, path -> photo(index + 1, path = path) }
        favorites = setOf("2", "4")
        val page = albumPage()
        assertEquals(
            listOf("Recents", "Camera", "Favorites", "Screenshots", "apple", "DCIM", "Download", "Google Photos", "Internal storage", "WhatsApp"),
            page.items.map { it.name },
        )
        assertEquals(listOf(8, 1, 2) + List(7) { 1 }, page.items.map { it.count })
        assertEquals("the newest", listOf("8", "4", "4", "3"), page.items.take(4).map { it.coverOrNull?.id })
        assertEquals(PhotoAlbum.Kind.entries - setOf(PhotoAlbum.Kind.KIND_UNSPECIFIED, PhotoAlbum.Kind.UNRECOGNIZED), page.items.map { it.kind }.distinct())
        assertNull(page.next)
        for (album in page.items) assertEquals(album.name, album.count, photosIn(album.id).size)
        assertEquals(listOf(4, 2), photosIn("/favorites"))
        assertEquals(listOf(2), photosIn("DCIM"))
        assertEquals("an album that is gone", emptyList<Int>(), photosIn("DCIM/Trips"))
    }

    @Test fun foldersThatBelongTogetherAreOneAlbum() {
        for ((path, name) in listOf(
            "DCIM/Camera/burst/1.jpg" to "Camera",
            "dcim/camera/1.jpg" to "Camera",
            "DCIM/Screenshots/1.jpg" to "Screenshots",
            "Pictures/Screenshots/Chat/1.jpg" to "Screenshots",
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent/1.jpg" to "WhatsApp",
            "WhatsApp/Media/WhatsApp Images/1.jpg" to "WhatsApp",
            "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images/1.jpg" to "WhatsApp Business",
            "Pictures/WhatsApp/1.jpg" to "WhatsApp",
            "Pictures/Camera/1.jpg" to "Camera",
        )) assertEquals(path, name, AlbumKey.of(path).name)
        assertEquals("only the one in DCIM is the camera's", PhotoAlbum.Kind.KIND_FOLDER, AlbumKey.of("Pictures/Camera/1.jpg").kind)
    }

    @Test fun thePagesHaveEveryAlbumOnce() {
        stored = (1..23).map { photo(it, path = "Pictures/Album ${it % 8}/$it.jpg") } + photo(24, path = "Download/Album 1/24.jpg")
        val pages = generateSequence(albumPage(limit = 4)) { last -> last.next?.let { albumPage(4, it) } }.toList()
        assertEquals(listOf(4, 4, 3), pages.map { it.items.size })
        assertEquals(albumPage().items, pages.flatMap { it.items })
        assertEquals("two folders with one name stay two", 11, albumPage().items.map { it.id }.distinct().size)

        val first = albumPage(limit = 4)
        stored = stored?.filterNot { it.path.startsWith("Download/") }
        assertEquals("the last one of the first page is gone", pages[1].items, albumPage(4, first.next).items)
    }

    @Test fun aPageOfAlbumsFitsInOneFrame() {
        stored = (1..200).map { photo(it, path = "Pictures/" + "é".repeat(120) + "$it/" + "é".repeat(120) + ".jpg") }
        val page = albumPage(limit = 200)
        assertTrue(page.items.size in 1..199 && page.next != null)
        assertTrue(photos.albums(albumListRequest(8, pageRequest(200))).serializedSize <= 65_000)
    }

    @Test fun recentsAndFavoritesAreThereWithoutPhotos() {
        assertEquals(listOf("Recents" to 0, "Favorites" to 0), albumPage().items.map { it.name to it.count })
        assertTrue(albumPage().items.all { !it.hasCover() })
        stored = null
        assertEquals(peerMessage { filesFailed = fileListFailure(8, Reason.REASON_UNREADABLE) }, photos.albums(albumListRequest(8, pageRequest(9))))
        isAllowed = false
        assertEquals(peerMessage { filesFailed = fileListFailure(8, Reason.REASON_NO_ACCESS) }, photos.albums(albumListRequest(8, pageRequest(9))))
    }

    @Test fun aThumbnailAlwaysHasAnAnswer() {
        thumbnails["1"] = byteArrayOf(1, 2)
        thumbnails["2"] = ByteArray(MAX_CONTENT_BYTES + 1)
        assertEquals(thumbnail(5, byteArrayOf(1, 2)), photos.thumbnail(thumbnailRequest(5, "1")))
        assertEquals("too large for a frame", thumbnail(5, ByteArray(0)), photos.thumbnail(thumbnailRequest(5, "2")))
        assertEquals("gone", thumbnail(5, ByteArray(0)), photos.thumbnail(thumbnailRequest(5, "3")))
        isAllowed = false
        assertEquals(thumbnail(5, ByteArray(0)), photos.thumbnail(thumbnailRequest(5, "1")))
    }
}

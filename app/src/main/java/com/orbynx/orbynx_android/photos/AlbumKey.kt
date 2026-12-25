package com.orbynx.orbynx_android.photos

import com.orbynx.protocol.PhotoAlbum.Kind
import java.util.Locale

/**
 * Names one album, and knows where it belongs. All of it follows from [id], so
 * a page of albums can continue after one that is gone.
 *
 * An album is a folder, and [id] its path. Those with an [id] that starts with
 * a slash, which no path does, collect photos from several folders.
 */
internal data class AlbumKey(val id: String) : Comparable<AlbumKey> {
    val kind: Kind
        get() = when (this) {
            RECENTS -> Kind.KIND_RECENTS
            CAMERA -> Kind.KIND_CAMERA
            FAVORITES -> Kind.KIND_FAVORITES
            SCREENSHOTS -> Kind.KIND_SCREENSHOTS
            else -> Kind.KIND_FOLDER
        }

    val name: String
        get() = when (this) {
            RECENTS -> "Recents"
            CAMERA -> "Camera"
            FAVORITES -> "Favorites"
            SCREENSHOTS -> "Screenshots"
            TOP -> "Internal storage"
            else -> MESSENGERS[this] ?: id.substringAfterLast('/')
        }

    /** The special ones in the order of [Kind], then the others by name. */
    override fun compareTo(other: AlbumKey) = compareValuesBy(this, other, { it.kind }, { it.name.lowercase(Locale.ROOT) }, { it.id })

    companion object {
        val RECENTS = AlbumKey("/recents")
        val CAMERA = AlbumKey("/camera")
        val FAVORITES = AlbumKey("/favorites")
        val SCREENSHOTS = AlbumKey("/screenshots")

        /** Photos that are in no folder. */
        val TOP = AlbumKey("/")

        /** Each has a folder of its own with many more below it, such as one for sent photos. */
        private val MESSENGERS = mapOf(AlbumKey("/whatsapp") to "WhatsApp", AlbumKey("/whatsapp-business") to "WhatsApp Business")

        /** The album of the folder that a photo is in. Android treats upper and lower case alike in paths. */
        fun of(path: String): AlbumKey {
            val folders = path.split('/').dropLast(1)
            // Some phones save a burst in folders below the one of the camera, or sort the screenshots by app.
            if (folders.size > 1 && folders[0].equals("DCIM", true) && folders[1].equals("Camera", true)) return CAMERA
            if (folders.any { it.equals("Screenshots", true) }) return SCREENSHOTS
            for ((messenger, name) in MESSENGERS) {
                if (folders.zipWithNext().any { (app, media) -> app.equals(name, true) && media.equals("Media", true) }) return messenger
            }
            return if (folders.isEmpty()) TOP else AlbumKey(folders.joinToString("/"))
        }
    }
}

package com.orbynx.orbynx_android.photos

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.util.Size
import androidx.core.graphics.createBitmap
import com.orbynx.orbynx_android.communication.MAX_CONTENT_BYTES
import com.orbynx.orbynx_android.communication.PhotoLimits
import com.orbynx.protocol.photo
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * When a photo was taken, or saved if it doesn't say. Many have no time in them,
 * such as screenshots, and Android gives a time before 1970 for broken ones.
 */
internal fun takenSeconds(takenMillis: Long?, modifiedSeconds: Long): Long =
    (takenMillis?.takeIf { it > 0 }?.div(1000) ?: modifiedSeconds).coerceIn(0, PhotoLimits.MAX_TIME)

/**
 * The photos that Android knows on the internal storage. Its index leaves out
 * hidden folders, the trash and photos that are still being saved.
 */
class MediaStorePhotos(private val resolver: ContentResolver) {
    /** Blocking. `null` if the index can't be read. */
    fun all(): List<StoredPhoto>? {
        // "All files access" opens this collection. The one for images has a permission of its own.
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val selection = "${FileColumns.MEDIA_TYPE} = ${FileColumns.MEDIA_TYPE_IMAGE}"
        return try {
            resolver.query(collection, COLUMNS, selection, null, null)?.use { rows ->
                buildList(rows.count) { while (rows.moveToNext()) photo(rows)?.let(::add) }
            }
        } catch (_: RuntimeException) {
            null // Such as no access any more, or the media storage crashed.
        }
    }

    /** In the order of [COLUMNS]. */
    private fun photo(row: Cursor): StoredPhoto? {
        val name = row.getString(2) ?: return null
        val isTurned = row.getInt(9) % 180 != 0
        val shownWidth = pixels(row, if (isTurned) 8 else 7)
        val shownHeight = pixels(row, if (isTurned) 7 else 8)
        val photo = photo {
            id = row.getLong(0).toString()
            path = row.getString(1).orEmpty().removePrefix("/") + name // The folder ends with a slash. The top is only that.
            taken = takenSeconds(if (row.isNull(3)) null else row.getLong(3), row.getLong(4))
            size = maxOf(0, row.getLong(5))
            row.getString(6)?.takeIf { it.length <= PhotoLimits.MAX_TYPE_BYTES }?.let { type = it }
            if (shownWidth != null && shownHeight != null) {
                width = shownWidth
                height = shownHeight
            }
        }
        return StoredPhoto(photo, isFavorite = row.getInt(10) != 0)
    }

    private fun pixels(row: Cursor, column: Int): Int? = row.getInt(column).takeIf { it in 1..PhotoLimits.MAX_PIXELS }

    /** Blocking. Android makes it once and keeps it. `null` for a photo that is gone or broken. */
    fun thumbnail(id: String): ByteArray? {
        val photo = ContentUris.withAppendedId(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), id.toLongOrNull() ?: return null,
        )
        return try {
            jpeg(resolver.loadThumbnail(photo, Size(PhotoLimits.THUMBNAIL_SIZE, PhotoLimits.THUMBNAIL_SIZE), null))
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null // A decoder that fails, or no access any more.
        }
    }

    private fun jpeg(thumbnail: Bitmap): ByteArray? {
        // Android may give a larger one. JPEG has no transparency, so it gets a white background.
        val scale = minOf(1f, PhotoLimits.THUMBNAIL_SIZE.toFloat() / maxOf(thumbnail.width, thumbnail.height))
        val width = maxOf(1, (thumbnail.width * scale).roundToInt())
        val height = maxOf(1, (thumbnail.height * scale).roundToInt())
        val small = createBitmap(width, height)
        Canvas(small).apply {
            drawColor(Color.WHITE)
            drawBitmap(thumbnail, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return QUALITIES.firstNotNullOfOrNull { quality ->
            val bytes = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, quality, bytes)
            bytes.toByteArray().takeIf { it.size <= MAX_CONTENT_BYTES }
        }
    }

    private companion object {
        val COLUMNS = arrayOf(
            FileColumns._ID, FileColumns.RELATIVE_PATH, FileColumns.DISPLAY_NAME, FileColumns.DATE_TAKEN, FileColumns.DATE_MODIFIED,
            FileColumns.SIZE, FileColumns.MIME_TYPE, FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.ORIENTATION,
            FileColumns.IS_FAVORITE,
        )

        /** The first that fits in one message. */
        val QUALITIES = listOf(80, 55, 30)
    }
}

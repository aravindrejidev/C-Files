package com.cfiles.app.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

enum class MediaFilter(val label: String) {
    All("All"),
    Photos("Photos"),
    Videos("Videos")
}

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val isVideo: Boolean,
    val name: String,
    val mime: String,
    /** Seconds since the epoch (date taken when known, otherwise date added). */
    val dateSec: Long
) {
    val key: Long get() = if (isVideo) -id else id
}

/**
 * Photos and videos of the whole device through MediaStore (no file walking), newest first, plus a
 * small thumbnail loader with an in-memory cache. Needs the media permission (READ_MEDIA_* on
 * Android 13+, READ_EXTERNAL_STORAGE before that).
 */
object GalleryStore {

    /** Reads at most this many items; a gallery of more than this is paged by date in a later phase. */
    private const val MAX_ITEMS = 60_000

    // A bitmap cache of about one eighth of the heap, counted in kilobytes.
    private val cache = object : LruCache<Long, Bitmap>((Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt()) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }

    // Decoding thumbnails is cheap but not free: never run more than a few at once while scrolling.
    private val gate = Semaphore(4)

    suspend fun query(context: Context): List<MediaItem> = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        val out = ArrayList<MediaItem>()
        readInto(cr, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, out)
        readInto(cr, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, out)
        out.sortByDescending { it.dateSec }
        if (out.size > MAX_ITEMS) out.subList(MAX_ITEMS, out.size).clear()
        out
    }

    private fun readInto(cr: ContentResolver, base: Uri, video: Boolean, out: MutableList<MediaItem>) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_ADDED,
            if (video) MediaStore.Video.VideoColumns.DATE_TAKEN else MediaStore.Images.ImageColumns.DATE_TAKEN
        )
        try {
            cr.query(base, projection, null, null, null)?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val iTaken = c.getColumnIndex(projection[4])
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val taken = if (iTaken >= 0 && !c.isNull(iTaken)) c.getLong(iTaken) / 1000L else 0L
                    out.add(
                        MediaItem(
                            id = id,
                            uri = ContentUris.withAppendedId(base, id),
                            isVideo = video,
                            name = c.getString(iName) ?: "",
                            mime = c.getString(iMime) ?: if (video) "video/*" else "image/*",
                            dateSec = if (taken > 0L) taken else c.getLong(iAdded)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // permission revoked while the query ran: show whatever was read before
        } catch (_: RuntimeException) {
            // a broken MediaStore provider must not crash the app
        }
    }

    fun cached(item: MediaItem): ImageBitmap? = cache.get(item.key)?.asImageBitmap()

    /** Thumbnail close to [sizePx] on its longer side, or null when it cannot be produced. */
    suspend fun thumbnail(context: Context, item: MediaItem, sizePx: Int): ImageBitmap? {
        cache.get(item.key)?.let { return it.asImageBitmap() }
        val bmp = gate.withPermit {
            withContext(Dispatchers.IO) { load(context.contentResolver, item, sizePx) }
        } ?: return null
        cache.put(item.key, bmp)
        return bmp.asImageBitmap()
    }

    @Suppress("DEPRECATION")
    private fun load(cr: ContentResolver, item: MediaItem, sizePx: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            cr.loadThumbnail(item.uri, Size(sizePx, sizePx), null)
        } else if (item.isVideo) {
            MediaStore.Video.Thumbnails.getThumbnail(cr, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
        } else {
            MediaStore.Images.Thumbnails.getThumbnail(cr, item.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
        }
    } catch (_: Exception) {
        null
    }
}

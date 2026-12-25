package com.markfoundry.gallery.ml

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.provider.MediaStore
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.SizedPool
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The library as the scan sees it: MediaStore, minus hidden albums, the Trash and [vaultIds]. */
class MediaStoreScanLibrary(
    private val context: Context,
    /** Ids moving into the Vault; the vault module can provide them. Vaulted originals leave MediaStore anyway. */
    private val vaultIds: () -> Set<Long> = { emptySet() },
) : ScanLibrary {
    override fun hasAccess(): Boolean = MediaAccess.current(context) != Access.NONE

    /** Null when either list could not be read: a failed read must not look like a library with no photos. */
    override fun view(): LibraryView? {
        val full = MediaAccess.current(context) == Access.FULL
        val hidden = OrganizeStores.albumPrefs(context).flow.value.hidden
        val volumes = attachedVolumes(context)
        val live = MediaSource.read(context)
        val bin = MediaSource.read(context, trashed = true)
        if (live !is MediaRead.Items || bin !is MediaRead.Items) {
            val why = (live as? MediaRead.Failed ?: bin as MediaRead.Failed).reason
            Log.w(TAG, "view: library could not be read ($why); nothing is forgotten")
            return null
        }
        return ScanRules.view(live.items, bin.items, hidden, vaultIds(), full, volumes)
    }

    private companion object {
        const val TAG = "PeopleScan"
    }
}

/**
 * The external volumes Android has mounted now (internal storage, a memory card, a USB drive), for [LibraryView.volumes];
 * null when MediaStore will not say. Read next to the library, so a card that is out holds its photos' faces.
 */
fun attachedVolumes(context: Context): Set<String>? = try {
    MediaStore.getExternalVolumeNames(context).toSet()
} catch (e: Exception) {
    Log.w("PeopleScan", "attachedVolumes: MediaStore would not say", e)
    null
}

/**
 * Decodes a photo with orientation applied, at most [longSide] pixels on its long side, into plain ARGB.
 * The quality gate's 112 px minimum is measured in this image, which is also the one crops are warped
 * from, so an accepted face is never blown up much into the 112 px crop.
 */
class ImageDecoderPhotoDecoder(private val context: Context, private val longSide: Int = ANALYSIS_LONG_SIDE) : PhotoDecoder {
    override fun recycle(image: ArgbImage) = pixels.give(image.pixels)

    override fun decode(photoId: Long): ArgbImage? {
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoId)
        return try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val scale = min(1f, longSide.toFloat() / max(w, h))
                if (scale < 1f) decoder.setTargetSize(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
            }
            val bmp = if (decoded.config == Bitmap.Config.ARGB_8888) decoded else decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() }
            val px = pixels.take(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            ArgbImage(bmp.width, bmp.height, px).also { bmp.recycle() }
        } catch (_: Exception) {
            Log.w(TAG, "decode: photo could not be read")
            null
        } catch (_: OutOfMemoryError) {
            Log.w(TAG, "decode: photo too large to read")
            null
        }
    }

    companion object {
        /**
         * A 12 MP photo decoded at 1600 px is a 7.7 MB pixel array; a scan makes one per photo and a camera roll has only a few
         * sizes, so the arrays are reused instead of each becoming garbage (docs/EFFICIENCY.md). One pool for the process,
         * emptied on a memory trim.
         */
        private val pixels = SizedPool<IntArray>(maxKept = 2, maxBytes = 16L shl 20, bytesPer = 4, create = { IntArray(it) }, size = { it.size })
            .also { Perf.onShortage(it::clear) }

        /** Long side of the image faces are detected in and cropped from. A calibration constant. */
        const val ANALYSIS_LONG_SIDE = 1600
        private const val TAG = "PeopleScan"
    }
}

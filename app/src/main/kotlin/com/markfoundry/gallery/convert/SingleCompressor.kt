package com.markfoundry.gallery.convert

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import com.markfoundry.gallery.log.Log
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.cameraDateMs
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.actions.PfdSource
import com.markfoundry.gallery.edit.EditSource
import com.markfoundry.gallery.edit.MediaFeatures
import com.markfoundry.gallery.edit.ReplaceBlock
import com.markfoundry.gallery.edit.ReplaceRules
import com.markfoundry.gallery.edit.Saver
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** What "Compress..." knows about one photo before anything is made. */
class CompressFacts(
    val kind: CompressKind,
    val features: MediaFeatures,
    /** The extension the result keeps (jpg, webp, png). */
    val ext: String,
    /** An animated WebP or PNG: a smaller file would keep its first frame only, so it is not compressed. */
    val animated: Boolean = false,
    /** What Samsung's trailer holds (edit history, camera data, a portrait's blur data), null when there is none. */
    val samsung: SamsungTrailer.Kind? = null,
    /** The editor's one-hour backup of this photo exists (or a write of it was not finished): the copy is saved instead of a replace. */
    val backupKept: Boolean,
    /** Photos may read photo locations: without it a copy's bytes come without them. */
    val canReadLocation: Boolean = true,
) {
    val losesSamsungData: Boolean get() = CompressPlan.losesSamsungData(samsung)
}

/**
 * "Compress..." (owner request 12-25): the photo decoded once at the chosen size (ImageDecoder.setTargetSize, so a resize
 * never holds the full picture too) and encoded again in its own format. The estimate compresses into a stream that only
 * counts; a save writes a temp file with the carried EXIF. Memory stays bounded: one bitmap at a time, recycled at once.
 */
class SingleCompressor(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    private val canReadLocation: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun readUri(item: MediaItem): Uri = if (canReadLocation) MediaStore.setRequireOriginal(item.uri) else item.uri

    /** The photo's kind and features, or null when "Compress..." is not offered for it (videos, HEIC, AVIF, GIF, motion in the trash). */
    fun facts(item: MediaItem): CompressFacts? {
        if (item.isVideo || item.source != null || item.expiresSec > 0) return null
        val uri = readUri(item)
        val mime = item.mime.lowercase(java.util.Locale.ROOT)
        val head = if (mime == "image/webp" || mime == "image/png") {
            runCatching { resolver.openInputStream(uri)?.use { it.readNBytes(HEAD_BYTES) } }.getOrNull() ?: ByteArray(0)
        } else {
            ByteArray(0)
        }
        val kind = CompressPlan.kind(item.mime, lossless = ReplaceRules.isLosslessWebp(head)) ?: return null
        val animated = (mime == "image/webp" && CompressPlan.isAnimatedWebp(head)) || (mime == "image/png" && CompressPlan.isAnimatedPng(head))
        val features = EditSource.readFeatures(resolver, uri)
        val ext = when (kind) {
            CompressKind.JPEG -> "jpg"
            CompressKind.WEBP_LOSSY -> "webp"
            CompressKind.RESIZE_ONLY -> if (mime == "image/png") "png" else "webp"
        }
        val samsung = if (kind == CompressKind.JPEG) {
            runCatching { resolver.openFileDescriptor(uri, "r")?.let(::PfdSource)?.use { SamsungTrailer.read(it)?.let(SamsungTrailer::kindOf) } }.getOrNull()
        } else {
            null
        }
        return CompressFacts(kind, features, ext, animated, samsung, item.id in KeptBackups.ids(app), canReadLocation)
    }

    /**
     * Whether the original can be replaced by the smaller file in place. [hasAlpha] and [hasGainmap] come from the decoded picture;
     * with [stripLocation] on the location is dropped on purpose, so it does not matter that Photos cannot read it.
     */
    fun replaceBlock(item: MediaItem, facts: CompressFacts, hasAlpha: Boolean, hasGainmap: Boolean = false, stripLocation: Boolean = false): ReplaceBlock? =
        ReplaceRules.block(
            item.mime, facts.features, hasAlpha, CompressPlan.locationReadable(canReadLocation, stripLocation),
            animated = facts.animated, hasGainmap = hasGainmap, samsungData = facts.losesSamsungData, backupKept = facts.backupKept,
        )

    private fun format(kind: CompressKind, mime: String): Bitmap.CompressFormat = when (kind) {
        CompressKind.JPEG -> Bitmap.CompressFormat.JPEG
        CompressKind.WEBP_LOSSY -> Bitmap.CompressFormat.WEBP_LOSSY
        CompressKind.RESIZE_ONLY -> if (mime.equals("image/png", true)) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.WEBP_LOSSLESS
    }

    /** The photo at [resize]'s size, software pixels, upright, its gain map (if any) noted and let go of; null when it would not fit the phone's memory. */
    internal fun decode(item: MediaItem, resize: ResizeTo): SingleDecode.Decoded? {
        val budget = DecodeBudget.forTotalMemory(Saver.totalMemory(app))
        var fits = true
        val decoded = SingleDecode.decode(ImageDecoder.createSource(resolver, readUri(item))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val t = CompressPlan.target(info.size.width, info.size.height, resize)
            if (!DecodeBudget.allows(t.width, t.height, budget)) {
                fits = false
                // The smallest legal decode: the result is thrown away below.
                d.setTargetSampleSize(MAX_SAMPLE)
            } else if (t.width != info.size.width || t.height != info.size.height) {
                d.setTargetSize(t.width, t.height)
            }
        }
        if (!fits) {
            decoded.bitmap.recycle()
            return null
        }
        return decoded
    }

    /** A session over one photo for the sheet: one decoded picture at a time, released by [CompressSession.close]. */
    fun session(item: MediaItem, facts: CompressFacts) = CompressSession(this, item, facts)

    /** What a save wrote: the file, its pixel size, whether the original's EXIF (dates, camera) went into it, and whether a gain map was dropped on the way. */
    class Rendered(val file: File, val width: Int, val height: Int, val exifCarried: Boolean, val hadGainmap: Boolean)

    /**
     * Writes [item] at [preset] and [resize] into [out], carrying its EXIF (dates, camera, and the location unless
     * [stripLocation], which holds for a replaced original too); null when it would not fit the phone's memory. A copy gets the
     * original's date so it sorts beside it; a replaced original keeps what it had ([forReplace]).
     */
    fun render(item: MediaItem, facts: CompressFacts, preset: CompressPreset, resize: ResizeTo, stripLocation: Boolean, forReplace: Boolean, out: File): Rendered? {
        val decoded = decode(item, resize) ?: return null
        val bitmap = decoded.bitmap
        try {
            val quality = CompressPlan.quality(facts.kind, preset) ?: FULL_QUALITY
            FileOutputStream(out).use { check(bitmap.compress(format(facts.kind, item.mime), quality, it)) { "SingleCompressor.render: the encoder refused" } }
            val carried = carryExif(item, facts, out, bitmap.width, bitmap.height, stripLocation, forReplace)
            return Rendered(out, bitmap.width, bitmap.height, carried, decoded.gainmap)
        } finally {
            bitmap.recycle()
        }
    }

    /** True when the EXIF went into [out]; false when the original had none or a PNG/WebP would not take it (the picture is kept without). */
    private fun carryExif(item: MediaItem, facts: CompressFacts, out: File, w: Int, h: Int, stripLocation: Boolean, forReplace: Boolean): Boolean {
        val source = EditSource.readExif(resolver, readUri(item))
        if (source.isEmpty() && facts.kind != CompressKind.JPEG) return false
        val tags = CompressPlan.exifTags(source, stripLocation, forReplace, item.fileDateMs, ZoneId.systemDefault(), w, h, item.cameraDateMs)
        return try {
            ExifInterface(out).apply {
                for ((tag, value) in tags) setAttribute(tag, value)
                saveAttributes()
            }
            true
        } catch (e: Exception) {
            // A JPEG without its dates and camera is a different photo: fail the save. Others keep the picture only.
            if (facts.kind == CompressKind.JPEG) throw e
            Log.w(TAG, "carryExif: ${item.id} written without EXIF", e)
            false
        }
    }

    /** A stream that only counts the bytes written. */
    private class Counting : OutputStream() {
        var bytes = 0L

        override fun write(b: Int) {
            bytes++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            bytes += len
        }
    }

    /** One photo's decoded picture for the sheet, and the size of the file each setting would make. */
    class CompressSession internal constructor(private val owner: SingleCompressor, private val item: MediaItem, private val facts: CompressFacts) : Closeable {
        private val mutex = Mutex()
        private var bitmap: Bitmap? = null
        private var forResize: ResizeTo? = null
        @Volatile private var closed = false
        @Volatile private var releaseAsked = false

        /** Whether the decoded picture has see-through pixels (known after the first estimate). */
        @Volatile var hasAlpha: Boolean = false
            private set

        /** Whether the decoder found an Ultra HDR gain map on the picture, whatever the file's XMP says (known after the first estimate). */
        @Volatile var hasGainmap: Boolean = false
            private set

        /**
         * The bytes of the file [preset] and [resize] would make (the EXIF the copy carries included, about), or null when the
         * picture would not fit the phone's memory. One at a time; the picture is decoded again only when [resize] changes.
         */
        suspend fun estimate(preset: CompressPreset, resize: ResizeTo): Long? {
            mutex.lock()
            try {
                return withContext(Dispatchers.IO) {
                    if (closed) return@withContext null
                    if (bitmap == null || forResize != resize) {
                        bitmap?.recycle()
                        bitmap = null
                        val decoded = owner.decode(item, resize)
                        bitmap = decoded?.bitmap
                        hasGainmap = decoded?.gainmap == true
                        forResize = resize
                    }
                    val b = bitmap ?: return@withContext null
                    hasAlpha = b.hasAlpha() && facts.kind != CompressKind.JPEG
                    val counting = Counting()
                    val quality = CompressPlan.quality(facts.kind, preset) ?: FULL_QUALITY
                    check(b.compress(owner.format(facts.kind, item.mime), quality, counting)) { "estimate: the encoder refused" }
                    counting.bytes + EXIF_ALLOWANCE
                }
            } finally {
                if (closed || releaseAsked) drop()
                releaseAsked = false
                mutex.unlock()
            }
        }

        private fun drop() {
            bitmap?.recycle()
            bitmap = null
            forResize = null
        }

        /**
         * Lets go of the decoded picture (a run is about to decode its own, or the app left the screen: up to 64 megapixels, about
         * 256 MB, must not stay with an app in the background), now or as soon as the estimate that is running ends; the next
         * estimate decodes it again.
         */
        fun release() {
            releaseAsked = true
            if (mutex.tryLock()) {
                drop()
                releaseAsked = false
                mutex.unlock()
            }
        }

        /** Releases the picture now, or as soon as the estimate that is running ends, for good. */
        override fun close() {
            closed = true
            release()
        }
    }

    private companion object {
        const val TAG = "SingleCompress"
        const val HEAD_BYTES = 64 * 1024
        const val FULL_QUALITY = 100
        const val MAX_SAMPLE = 32

        /** The carried EXIF is small (no thumbnail, no maker note); this is a mid guess of it. */
        const val EXIF_ALLOWANCE = 2_000L
    }
}

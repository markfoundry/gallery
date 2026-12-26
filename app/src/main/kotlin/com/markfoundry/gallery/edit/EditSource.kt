package com.markfoundry.gallery.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile

/** A screen-size copy of the photo to edit on, plus what the editor needs to know about the file. */
class EditPreview(
    val frame: SourceFrame,
    val raster: IntRaster,
    val features: MediaFeatures,
    val hasAlpha: Boolean,
)

/**
 * Decoding for the editor. JPEG, PNG and WebP go through [BitmapRegionDecoder]: stored pixels (no EXIF
 * rotation applied) for both the preview and the export, so the renderer applies the orientation in
 * one place. Other formats (HEIC, AVIF, GIF) go through [ImageDecoder], which returns upright pixels;
 * their frame then has orientation 1.
 */
object EditSource {
    private val regionMimes = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")

    /** Rows per decoded band for the export: bands of about 4 MP (16 MB) whatever the width. */
    private const val BAND_PIXELS = 4_000_000

    /**
     * The preview. Formats decoded whole are refused above [wholeBudget] pixels ([ImageTooLargeException]) before
     * anything is allocated: the export would have to decode them at full size.
     */
    fun loadPreview(resolver: ContentResolver, uri: Uri, mime: String, maxSide: Int, wholeBudget: Long = DecodeBudget.DEFAULT_PIXELS): EditPreview {
        val features = readFeatures(resolver, uri)
        if (mime.lowercase() in regionMimes) {
            regionDecoder(resolver, uri)?.let { dec ->
                try {
                    val frame = SourceFrame(dec.width, dec.height, orientation(resolver, uri))
                    var sample = 1
                    while (maxOf(dec.width, dec.height) / (sample * 2) >= maxSide) sample *= 2
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val bitmap = dec.decodeRegion(Rect(0, 0, dec.width, dec.height), opts)
                    if (bitmap != null) return preview(frame, bitmap, maxSide, features)
                } finally {
                    dec.recycle()
                }
            }
        }
        var full = SourceFrame(1, 1)
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
            DecodeBudget.check(info.size.width, info.size.height, wholeBudget)
            full = SourceFrame(info.size.width, info.size.height)
            val (w, h) = Resample.fit(info.size.width, info.size.height, maxSide)
            d.setTargetSize(w, h)
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        // The frame must have the decoded picture's shape (ImageDecoder returns upright pixels).
        if ((bitmap.width > bitmap.height) != (full.width > full.height) && bitmap.width != bitmap.height) {
            full = SourceFrame(full.height, full.width)
        }
        return preview(full, bitmap, maxSide, features)
    }

    private fun preview(frame: SourceFrame, bitmap: Bitmap, maxSide: Int, features: MediaFeatures): EditPreview {
        var raster = bitmap.toRaster()
        val hasAlpha = bitmap.hasAlpha() && raster.pixels.any { Pixels.a(it) < 255 }
        bitmap.recycle()
        if (hasAlpha) for (i in raster.pixels.indices) raster.pixels[i] = Pixels.flattenOnWhite(raster.pixels[i])
        val (w, h) = Resample.fit(raster.width, raster.height, maxSide)
        if (w != raster.width || h != raster.height) raster = Resample.downscale(raster, w, h)
        return EditPreview(frame, raster, features, hasAlpha)
    }

    /**
     * Decodes the whole photo into a [SpillRaster] at [file], one band of rows at a time (about 16 MB of
     * Bitmap plus the same in an IntArray at once). Formats without a region decoder are decoded whole, and refused
     * above [wholeBudget] pixels ([ImageTooLargeException], from the header, before the pixels are allocated).
     */
    fun spill(resolver: ContentResolver, uri: Uri, mime: String, file: File, wholeBudget: Long = DecodeBudget.DEFAULT_PIXELS): Pair<SourceFrame, SpillRaster> {
        if (mime.lowercase() in regionMimes) {
            regionDecoder(resolver, uri)?.let { dec ->
                try {
                    val frame = SourceFrame(dec.width, dec.height, orientation(resolver, uri))
                    val spill = SpillRaster.create(file, dec.width, dec.height, ::reserveOnDisk)
                    try {
                        val rows = (BAND_PIXELS / dec.width).coerceIn(16, dec.height)
                        val buf = IntArray(dec.width * rows)
                        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                        var y = 0
                        while (y < dec.height) {
                            val n = minOf(rows, dec.height - y)
                            val band = dec.decodeRegion(Rect(0, y, dec.width, y + n), opts) ?: error("EditSource.spill: band $y failed")
                            band.getPixels(buf, 0, dec.width, 0, 0, dec.width, n)
                            band.recycle()
                            spill.writeRows(y, buf, 0, n)
                            y += n
                        }
                        return frame to spill
                    } catch (e: Exception) {
                        spill.close()
                        throw e
                    }
                } finally {
                    dec.recycle()
                }
            }
        }
        // Whole-image fallback: needs the full Bitmap in memory once.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
            DecodeBudget.check(info.size.width, info.size.height, wholeBudget)
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            val spill = SpillRaster.create(file, bitmap.width, bitmap.height, ::reserveOnDisk)
            val buf = IntArray(bitmap.width)
            for (y in 0 until bitmap.height) {
                bitmap.getPixels(buf, 0, bitmap.width, 0, y, bitmap.width, 1)
                spill.writeRows(y, buf, 0, 1)
            }
            return SourceFrame(bitmap.width, bitmap.height) to spill
        } finally {
            bitmap.recycle()
        }
    }

    private fun regionDecoder(resolver: ContentResolver, uri: Uri): BitmapRegionDecoder? = try {
        resolver.openInputStream(uri)?.use { input ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(input)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(input, false)
            }
        }
    } catch (_: Exception) {
        null
    }

    fun orientation(resolver: ContentResolver, uri: Uri): Int = try {
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            ExifInterface(pfd.fileDescriptor).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: 1
    } catch (_: Exception) {
        1
    }

    /** EXIF tags of the original that [ExifCarry] copies. */
    fun readExif(resolver: ContentResolver, uri: Uri): Map<String, String> = try {
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            ExifCarry.READ.mapNotNull { tag -> exif.getAttribute(tag)?.let { tag to it } }.toMap()
        } ?: emptyMap()
    } catch (_: Exception) {
        emptyMap()
    }

    fun readFeatures(resolver: ContentResolver, uri: Uri): MediaFeatures = try {
        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { input ->
                val ch = input.channel
                val size = ch.size()
                val head = ByteArray(minOf(size, FeatureDetector.HEAD_BYTES.toLong()).toInt())
                readFully(input, head)
                val tailLen = minOf(size, FeatureDetector.TAIL_BYTES.toLong()).toInt()
                val tail = ByteArray(tailLen)
                ch.position(size - tailLen)
                readFully(input, tail)
                FeatureDetector.detect(head, tail)
            }
        } ?: MediaFeatures()
    } catch (_: Exception) {
        MediaFeatures()
    }

    private fun readFully(input: FileInputStream, into: ByteArray) {
        var off = 0
        while (off < into.size) {
            val n = input.read(into, off, into.size - off)
            if (n < 0) break
            off += n
        }
    }
}

fun Bitmap.toRaster(): IntRaster {
    val px = IntArray(width * height)
    getPixels(px, 0, width, 0, 0, width, height)
    return IntRaster(width, height, px)
}

fun IntRaster.toBitmap(): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)

/**
 * Sets the temp file's blocks aside so a full disk fails here as an IOException (the save says it could not save) and not as a
 * SIGBUS on the first write into a mapped page. Any other refusal (a file system without fallocate) is ignored: the file is
 * then sparse, as before.
 */
internal fun reserveOnDisk(file: RandomAccessFile, bytes: Long) {
    try {
        Os.posix_fallocate(file.fd, 0L, bytes)
    } catch (e: ErrnoException) {
        if (e.errno == OsConstants.ENOSPC || e.errno == OsConstants.EDQUOT) throw IOException("SpillRaster: no room for $bytes bytes", e)
    }
}

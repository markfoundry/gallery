package com.markfoundry.gallery.actions

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.HeifWriter
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.cameraDateMs
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.edit.EditSource
import com.markfoundry.gallery.edit.ExifCarry
import com.markfoundry.gallery.edit.Saver
import java.io.File
import java.time.ZoneId
import kotlin.math.max

/**
 * The encoders of the rotate (docs/ROTATE.md): decode the photo once, turn it, and write it in its own format at the
 * quality asked. The decode is never down-sampled: a photo that does not fit the phone's decode budget gets no encoder
 * (the screen then offers a JPEG copy, whose decode is down-sampled to fit, as the old Rotate's was). EXIF (date taken, GPS, camera, lens)
 * is copied from the original through ExifInterface, Orientation 1 and the new size.
 */
internal object RotateEncoders {
    private const val TAG = "RotateEncoders"
    private const val STOP_TIMEOUT_MS = 120_000L

    /** HeifWriter keeps the frame three times in the Java heap (1.5 bytes a pixel each) within 60 % of it. */
    private const val HEAP_BYTES_PER_PIXEL = 4.5
    private const val HEAP_SHARE = 0.6

    fun create(context: Context, item: MediaItem, degrees: Int, format: ReencodeFormat, canReadLocation: Boolean): RotateEncoder? {
        val app = context.applicationContext
        val resolver = app.contentResolver
        val budget = DecodeBudget.forTotalMemory(Saver.totalMemory(app))
        val heic = format == ReencodeFormat.HEIC
        return try {
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, item.uri)) { d, info, _ ->
                val w = info.size.width
                val h = info.size.height
                if (format == ReencodeFormat.JPEG) {
                    // The JPEG copy was asked for by name: it may come out smaller than the photo (decoded and turned together fit the budget).
                    d.setTargetSampleSize(RotateRules.jpegSampleSize(w, h, budget))
                } else if (!DecodeBudget.allows(w, h, budget / 2)) {
                    // PNG, WebP and HEIC are never down-sampled: the decoded picture and the turned one are alive together.
                    error("$w x $h does not fit the decode budget of $budget")
                }
                if (heic) {
                    val heap = (Runtime.getRuntime().maxMemory() * HEAP_SHARE / HEAP_BYTES_PER_PIXEL).toLong()
                    if (w.toLong() * h > minOf(heap, budget)) error("$w x $h does not fit a HEIC encode")
                    if (w % 2 != 0 || h % 2 != 0) error("$w x $h is odd")
                    d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                } else {
                    d.setUnpremultipliedRequired(true)
                }
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val turned = Turn.bitmap(decoded, degrees, exact = !heic)
            if (turned !== decoded) decoded.recycle()
            val readUri: Uri = if (canReadLocation) MediaStore.setRequireOriginal(item.uri) else item.uri
            val exif = EditSource.readExif(resolver, readUri)
            val carried = if (exif.isEmpty()) emptyMap() else ExifCarry.plan(exif, false, item.fileDateMs, ZoneId.systemDefault(), turned.width, turned.height, item.cameraDateMs)
            if (heic) heic(app, turned, carried) else BitmapEncoder(app.cacheDir, turned, format, carried)
        } catch (e: Throwable) {
            // Out of memory included: the original is untouched and the screen offers the way on.
            Log.w(TAG, "create: ${item.id} (${item.mime}) as ${format.name}: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun heic(context: Context, turned: Bitmap, exif: Map<String, String>): RotateEncoder? {
        val w = turned.width
        val h = turned.height
        val frame = ByteArray(Yuv420.size(w, h))
        val r0 = IntArray(w)
        val r1 = IntArray(w)
        for (y in 0 until h step 2) {
            turned.getPixels(r0, 0, w, 0, y, w, 1)
            turned.getPixels(r1, 0, w, 0, y + 1, w, 1)
            Yuv420.putRows(frame, w, h, y, r0, r1)
        }
        turned.recycle()
        val block = if (exif.isEmpty()) null else exifBlock(context.cacheDir, exif)
        if (exif.isNotEmpty() && block == null) return null
        return HeicEncoder(context.cacheDir, frame, w, h, block)
    }

    /** The EXIF block for HeifWriter: the tags written into a one-pixel JPEG by ExifInterface, and its APP1 payload taken back. */
    private fun exifBlock(cache: File, exif: Map<String, String>): ByteArray? {
        val tmp = File(cache, "rotate-exif-${System.nanoTime()}.jpg")
        return try {
            tmp.outputStream().use { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 50, it) }
            ExifInterface(tmp).apply {
                for ((tag, value) in exif) setAttribute(tag, value)
                saveAttributes()
            }
            ExifPayload.fromJpeg(tmp.readBytes())
        } catch (e: Exception) {
            Log.w(TAG, "exifBlock: ${e.javaClass.simpleName}: ${e.message}")
            null
        } finally {
            tmp.delete()
        }
    }

    /** PNG, WebP and JPEG through Bitmap.compress, EXIF written after. */
    private class BitmapEncoder(
        private val cache: File,
        private val bitmap: Bitmap,
        private val format: ReencodeFormat,
        private val exif: Map<String, String>,
    ) : RotateEncoder {
        override fun encode(quality: Int): File? {
            val out = File(cache, "rotate-enc-${System.nanoTime()}.${format.extension}")
            return try {
                val how = when (format) {
                    ReencodeFormat.PNG -> Bitmap.CompressFormat.PNG
                    ReencodeFormat.WEBP_LOSSLESS -> Bitmap.CompressFormat.WEBP_LOSSLESS
                    ReencodeFormat.WEBP_LOSSY -> Bitmap.CompressFormat.WEBP_LOSSY
                    else -> Bitmap.CompressFormat.JPEG
                }
                val ok = out.outputStream().buffered(256 * 1024).use { bitmap.compress(how, quality, it) }
                if (!ok) error("the encoder refused")
                if (exif.isNotEmpty()) {
                    ExifInterface(out).apply {
                        for ((tag, value) in exif) setAttribute(tag, value)
                        saveAttributes()
                    }
                }
                out
            } catch (e: Throwable) {
                Log.w(TAG, "encode: ${format.name} at $quality: ${e.javaClass.simpleName}: ${e.message}")
                out.delete()
                null
            }
        }

        override fun close() = bitmap.recycle()
    }

    /** HeifWriter with buffer input only (its bitmap input wrote noise on the emulator while reporting success). */
    private class HeicEncoder(private val cache: File, private val frame: ByteArray, private val w: Int, private val h: Int, private val exif: ByteArray?) : RotateEncoder {
        private val thread = HandlerThread("rotate-heic").apply { start() }
        private val handler = Handler(thread.looper)

        override fun encode(quality: Int): File? {
            val out = File(cache, "rotate-enc-${System.nanoTime()}.heic")
            return try {
                val writer = HeifWriter.Builder(out.path, w, h, HeifWriter.INPUT_MODE_BUFFER)
                    .setQuality(quality)
                    .setGridEnabled(true)
                    .setMaxImages(1)
                    .setHandler(handler)
                    .build()
                try {
                    writer.start()
                    writer.addYuvBuffer(ImageFormat.YUV_420_888, frame)
                    if (exif != null) writer.addExifData(0, exif, 0, exif.size)
                    writer.stop(STOP_TIMEOUT_MS)
                } finally {
                    writer.close()
                }
                out
            } catch (e: Throwable) {
                Log.w(TAG, "encode: HEIC at $quality: ${e.javaClass.simpleName}: ${e.message}")
                out.delete()
                null
            }
        }

        override fun close() {
            // HeifWriter.close() posts to this thread: let it run first.
            handler.post { thread.quitSafely() }
        }
    }

    /** Quarter turns of a bitmap. */
    object Turn {
        /**
         * [src] turned [degrees] clockwise. With [exact] and plain sRGB pixels the colours of see-through pixels are moved
         * untouched (no premultiply round trip); any other picture goes through Skia's matrix, which keeps its colour space.
         */
        fun bitmap(src: Bitmap, degrees: Int, exact: Boolean): Bitmap {
            val steps = Math.floorMod(degrees / 90, 4)
            if (steps == 0) return src
            val w = src.width
            val h = src.height
            val plain = exact && src.config == Bitmap.Config.ARGB_8888 && src.colorSpace == ColorSpace.get(ColorSpace.Named.SRGB)
            if (!plain) return Bitmap.createBitmap(src, 0, 0, w, h, Matrix().apply { postRotate(degrees.toFloat()) }, false)
            val swap = steps % 2 == 1
            val out = Bitmap.createBitmap(if (swap) h else w, if (swap) w else h, Bitmap.Config.ARGB_8888)
            out.setHasAlpha(src.hasAlpha())
            if (!src.isPremultiplied) out.isPremultiplied = false
            val outW = out.width
            val line = IntArray(if (swap) h else w)
            val column = IntArray(h)
            when (steps) {
                1 -> for (r in 0 until w) {
                    src.getPixels(column, 0, 1, r, 0, 1, h)
                    for (i in 0 until h) line[i] = column[h - 1 - i]
                    out.setPixels(line, 0, outW, 0, r, outW, 1)
                }
                3 -> for (r in 0 until w) {
                    src.getPixels(line, 0, 1, w - 1 - r, 0, 1, h)
                    out.setPixels(line, 0, outW, 0, r, outW, 1)
                }
                else -> for (r in 0 until h) {
                    src.getPixels(line, 0, w, 0, h - 1 - r, w, 1)
                    line.reverse()
                    out.setPixels(line, 0, outW, 0, r, outW, 1)
                }
            }
            return out
        }
    }

    /** What the phone's decoder shows of [file], as a [DecodeProbe]: a small decode, transparent areas on white. */
    fun probe(file: File): DecodeProbe? = try {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / PROBE_SIDE))
        }
        try {
            val w = bitmap.width
            val h = bitmap.height
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            DecodeProbe.of(w, h) { x, y -> luma(px[y * w + x]) }
        } finally {
            bitmap.recycle()
        }
    } catch (e: Throwable) {
        Log.w(TAG, "probe: ${file.name}: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    private const val PROBE_SIDE = 96

    private fun luma(argb: Int): Int {
        val a = argb ushr 24
        val y = (299 * ((argb shr 16) and 0xFF) + 587 * ((argb shr 8) and 0xFF) + 114 * (argb and 0xFF)) / 1000
        return (a * y + (255 - a) * 255) / 255
    }
}

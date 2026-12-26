package com.markfoundry.gallery.convert

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import com.markfoundry.gallery.log.Log
import androidx.heifwriter.HeifWriter
import com.markfoundry.gallery.settings.DurableJson
import java.io.Closeable
import java.io.File
import java.util.Random
import kotlin.math.log10
import org.json.JSONObject

/**
 * HeifWriter as the converter uses it (plan a): buffer input only (its bitmap input wrote noise on the emulator while
 * reporting success), one handler thread for every writer of a run (each writer would otherwise start a thread and
 * never stop it), and [stop] in milliseconds. Close it after the last [encode].
 */
class HeicCodec : Closeable {
    private val thread = HandlerThread("heic-convert").apply { start() }
    private val handler = Handler(thread.looper)

    /**
     * Encodes an I420 [frame] of [width] x [height] (even) into [out], with [exif] (`Exif\0\0` + TIFF) when given.
     * RestrictedApi: `close()` is `AutoCloseable.close` of the public [HeifWriter], but the library inherits it from its base class
     * `WriterBase`, which it marks `@RestrictTo(LIBRARY)` as a whole; there is no other way to release the writer.
     */
    @Suppress("RestrictedApi")
    fun encode(frame: ByteArray, width: Int, height: Int, quality: Int, exif: ByteArray?, out: File) {
        out.delete()
        val writer = HeifWriter.Builder(out.path, width, height, HeifWriter.INPUT_MODE_BUFFER)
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
    }

    override fun close() {
        // close() above posts to this thread: let it run first.
        handler.post { thread.quitSafely() }
    }

    companion object {
        const val STOP_TIMEOUT_MS = 120_000L
        const val MIME_HEIC = "image/vnd.android.heic"
    }
}

/** Decodes for the converter: software pixels in sRGB (a Display P3 JPG is converted, its out-of-gamut colours clipped). */
internal object HeicDecode {
    private const val TAG = "HeicConvert"

    fun srgb(source: ImageDecoder.Source, sample: Int = 1): Bitmap = ImageDecoder.decodeBitmap(source) { d, _, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        if (sample > 1) d.setTargetSampleSize(sample)
    }

    /**
     * An Ultra HDR photo decodes as its base (SDR) picture with the gain map attached for drawing on HDR screens. The
     * decoder, not the file's XMP, says whether there is one (API 34 and up; before that none is ever attached).
     */
    fun hasGainmap(bitmap: Bitmap): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap()

    /** The HEIC takes the base pixels only (HeifWriter cannot keep the gain map), so say so and let go of it. */
    fun dropGainmap(bitmap: Bitmap) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Log.i(TAG, "srgb: gain map not carried, base picture only")
            bitmap.gainmap = null
        }
    }

    /** The I420 frame of the top-left [w] x [h] region of [bitmap] (sRGB; both even, at most its size; all of it by default). */
    fun i420(bitmap: Bitmap, w: Int = bitmap.width, h: Int = bitmap.height): ByteArray =
        I420.frame(w, h) { y, into -> bitmap.getPixels(into, 0, w, 0, y, w, 1) }

    /**
     * Share of pixels outside sRGB by more than 3/255, from a 1/8 decode in extended sRGB. Zero for sRGB files (the
     * header says so before any pixel is decoded).
     */
    fun outOfGamut(source: () -> ImageDecoder.Source): Double {
        var space: ColorSpace? = null
        val small = ImageDecoder.decodeBitmap(source()) { d, info, _ ->
            space = info.colorSpace
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetSampleSize(GAMUT_SAMPLE)
            d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB))
        }
        try {
            if (space == null || space == ColorSpace.get(ColorSpace.Named.SRGB)) return 0.0
            val w = small.width
            val h = small.height
            var outside = 0
            for (y in 0 until h) for (x in 0 until w) {
                val c = small.getColor(x, y)
                if (out(c.red()) || out(c.green()) || out(c.blue())) outside++
            }
            return outside.toDouble() / (w * h).coerceAtLeast(1)
        } finally {
            small.recycle()
        }
    }

    private fun out(v: Float) = v < -GAMUT_SLACK || v > 1f + GAMUT_SLACK

    const val GAMUT_SAMPLE = 8
    const val GAMUT_SLACK = 3f / 255f

    /** More of the photo than this outside sRGB: "Vivid colours", the JPG stays (plan c). */
    const val GAMUT_LIMIT = 0.01
}

/**
 * Whether this phone can make HEIC (plan a): an `image/vnd.android.heic` encoder, or a `video/hevc` encoder that
 * takes 512 x 512 tiles, AND a round trip that comes back right: a 1024 x 768 ramp with noise is encoded and decoded
 * and must reach [MIN_PSNR]. The answer is kept per app version and system build in `no_backup/heic-convert`.
 */
object HeicSupport {
    private const val TAG = "HeicSupport"
    const val MIN_PSNR = 35.0
    const val FILE = "support.json"

    fun hasEncoder(): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { type ->
                when {
                    type.equals(HeicCodec.MIME_HEIC, true) -> true
                    type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) -> runCatching {
                        info.getCapabilitiesForType(type).videoCapabilities?.isSizeSupported(512, 512) == true
                    }.getOrDefault(false)
                    else -> false
                }
            }
        }
    }.getOrDefault(false)

    /** Hardware HEIC encoder present (for the docs and the log; the converter treats both the same). */
    fun encoders(): List<String> = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.flatMap { info ->
            info.supportedTypes.filter { it.equals(HeicCodec.MIME_HEIC, true) || it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) }
                .map { "${info.name} $it ${if (isHardware(info)) "hw" else "sw"}" }
        }
    }.getOrDefault(emptyList())

    private fun isHardware(info: MediaCodecInfo) = info.isHardwareAccelerated

    /** The answer kept for this app version and system build, or null when there is none yet: no self-test is run. Small file read: off the main thread. */
    fun cached(context: Context): Boolean? {
        val file = File(File(context.applicationContext.noBackupFilesDir, ConvertFiles.DIR), FILE)
        val key = "${appVersion(context)}|${Build.FINGERPRINT}"
        return runCatching { JSONObject(file.readText()) }.getOrNull()?.takeIf { it.optString("key") == key }?.optBoolean("ok")
    }

    /** The cached answer, or the self-test run now (a second or two, off the main thread). */
    fun check(context: Context): Boolean {
        val dir = File(context.applicationContext.noBackupFilesDir, ConvertFiles.DIR)
        val file = File(dir, FILE)
        val key = "${appVersion(context)}|${Build.FINGERPRINT}"
        cached(context)?.let { return it }
        val ok = hasEncoder() && selfTest(File(context.applicationContext.cacheDir, ConvertFiles.DIR))
        dir.mkdirs()
        DurableJson.write(file, JSONObject().put("key", key).put("ok", ok).put("encoders", encoders().joinToString("; ")).toString())
        return ok
    }

    private fun appVersion(context: Context): Long = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    }.getOrDefault(0L)

    /** Encodes a ramp with noise, decodes it back and compares; true when it is close enough. */
    fun selfTest(cache: File): Boolean {
        val w = 1024
        val h = 768
        val rnd = Random(5)
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val base = x * 255 / (w - 1)
                val n = rnd.nextInt(9) - 4
                val r = (base + n).coerceIn(0, 255)
                val g = (255 - base + n).coerceIn(0, 255)
                val b = (y * 255 / (h - 1)).coerceIn(0, 255)
                row[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            src.setPixels(row, 0, w, 0, y, w, 1)
        }
        cache.mkdirs()
        val out = File(cache, "selftest.heic")
        return try {
            val frame = HeicDecode.i420(src)
            HeicCodec().use { it.encode(frame, w, h, QualityPreset.HIGH.start, null, out) }
            val back = HeicDecode.srgb(ImageDecoder.createSource(out))
            val psnr = if (back.width == w && back.height == h) psnr(src, back) else 0.0
            back.recycle()
            Log.i(TAG, "selfTest: psnr=${"%.1f".format(psnr)} encoders=${encoders()}")
            psnr >= MIN_PSNR
        } catch (e: Throwable) {
            Log.w(TAG, "selfTest: failed", e)
            false
        } finally {
            src.recycle()
            out.delete()
        }
    }

    private fun psnr(a: Bitmap, b: Bitmap): Double {
        val w = a.width
        val ra = IntArray(w)
        val rb = IntArray(w)
        var se = 0.0
        for (y in 0 until a.height) {
            a.getPixels(ra, 0, w, 0, y, w, 1)
            b.getPixels(rb, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                for (shift in intArrayOf(16, 8, 0)) {
                    val d = ((ra[x] shr shift) and 0xFF) - ((rb[x] shr shift) and 0xFF)
                    se += d * d
                }
            }
        }
        val mse = se / (3.0 * w * a.height)
        return if (mse == 0.0) 99.0 else 10 * log10(255.0 * 255.0 / mse)
    }
}

/** The converter's own folders: `no_backup/heic-convert` (journal, support check) and `cache/heic-convert` (temp HEICs, samples). */
object ConvertFiles {
    const val DIR = "heic-convert"
    const val JOURNAL = "journal.jsonl"

    fun journal(context: Context) = File(File(context.applicationContext.noBackupFilesDir, DIR), JOURNAL)

    fun temp(context: Context) = File(context.applicationContext.cacheDir, DIR).apply { mkdirs() }
}

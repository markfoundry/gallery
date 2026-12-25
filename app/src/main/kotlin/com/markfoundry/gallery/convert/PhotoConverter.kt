package com.markfoundry.gallery.convert

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import com.markfoundry.gallery.actions.OpenSource
import com.markfoundry.gallery.actions.PfdSource
import com.markfoundry.gallery.edit.FeatureDetector
import java.io.File

/**
 * One JPG to one checked HEIC in the cache (plan g, steps 1 and 2), nothing in the library touched yet. Reads the
 * original bytes (`setRequireOriginal`, so GPS is real), applies the file rules of [SkipRules], decodes upright in
 * sRGB, writes I420 with the patched EXIF, then decodes the HEIC back and compares it with the frame it was given:
 * same size, luma SSIM at least the preset's floor, chroma within 3 of 255, at least 10 % smaller. A miss on the floor
 * is retried once at a higher quality. One photo at a time: the frame is the only big buffer.
 */
class PhotoConverter(context: Context, private val codec: HeicCodec) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    sealed interface Outcome {
        /** [file] is the checked HEIC in the cache; [portrait]: a Samsung portrait whose depth data is dropped. */
        data class Ready(val file: File, val quality: Int, val ssim: Double, val width: Int, val height: Int, val portrait: Boolean) : Outcome

        data class Kept(val reason: SkipReason) : Outcome
    }

    /** Timings of the last [convert], for the log and docs/HEIC-CONVERT.md. */
    var lastTimings: String = ""
        private set

    val canReadLocation: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun uriOf(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    private fun readUri(id: Long): Uri = if (canReadLocation) MediaStore.setRequireOriginal(uriOf(id)) else uriOf(id)

    private fun open(id: Long): OpenSource? = runCatching { resolver.openFileDescriptor(readUri(id), "r")?.let(::PfdSource) }.getOrNull()

    /** The file rules alone (the screen's check before a run): head and tail reads, no decode. */
    fun inspect(id: Long, allow: Allow): SkipRules.Verdict {
        val src = open(id) ?: return SkipRules.Verdict.Skip(SkipReason.UNREADABLE)
        return src.use { verdict(it, allow) }
    }

    private fun verdict(src: OpenSource, allow: Allow): SkipRules.Verdict {
        val info = JpegStructure.read(src)
        val block = info?.let { ExifBlock.extract(src, it) }
        val head = src.read(0, FeatureDetector.HEAD_BYTES)
        val tail = src.read((src.size - FeatureDetector.TAIL_BYTES).coerceAtLeast(0), FeatureDetector.TAIL_BYTES)
        val facts = SkipRules.FileFacts(info, FeatureDetector.detect(head, tail), SamsungTrailer.read(src), block?.let(ExifBlock::facts), block != null)
        return SkipRules.fromFile(facts, allow, canReadLocation)
    }

    /** The upright sRGB frame of a JPG that passed every rule, with its EXIF patched for it. */
    class Frame(val pixels: ByteArray, val width: Int, val height: Int, val exif: ByteArray?, val portrait: Boolean)

    /** A [Frame], or the reason the JPG stays. */
    sealed interface Prepared {
        class Ready(val frame: Frame) : Prepared

        data class Kept(val reason: SkipReason) : Prepared
    }

    /** Reads, checks and decodes one JPG (plan g, step 1). */
    fun prepare(id: Long, allow: Allow): Prepared {
        val src = open(id) ?: return Prepared.Kept(SkipReason.UNREADABLE)
        val exif: ByteArray?
        val portrait: Boolean
        src.use {
            val v = verdict(it, allow)
            if (v is SkipRules.Verdict.Skip) return Prepared.Kept(v.reason)
            val convert = v as SkipRules.Verdict.Convert
            portrait = convert.portrait
            val info = JpegStructure.read(it) ?: return Prepared.Kept(SkipReason.UNREADABLE)
            // Pictures the multi-picture index lists explain the bytes after the primary image where they really are: the
            // gain map of an Ultra HDR photo and extra images only when the user chose to drop them, large thumbnails always.
            val covered = MpfImages.ranges(MpfImages.classify(info, convert.ultraHdr), allowGainMap = allow.ultraHdr, allowExtra = allow.extraImages)
            SkipRules.trailing(it.size, JpegStructure.imageEnd(it, info), SamsungTrailer.read(it), covered)?.let { r -> return Prepared.Kept(r) }
            exif = ExifBlock.extract(it, info)
        }
        val gamut = runCatching { HeicDecode.outOfGamut { ImageDecoder.createSource(resolver, readUri(id)) } }.getOrElse { return Prepared.Kept(SkipReason.UNREADABLE) }
        if (gamut > HeicDecode.GAMUT_LIMIT) return Prepared.Kept(SkipReason.VIVID_COLOURS)
        return try {
            val bitmap = HeicDecode.srgb(ImageDecoder.createSource(resolver, readUri(id)))
            // The encoder needs even sides: an odd photo is encoded without its last column and/or row (at most one pixel),
            // when the user allows it. Everything after this (the frame, the check against it, the EXIF) is of that region.
            val odd = OddSize.isOdd(bitmap.width, bitmap.height)
            val (w, h) = (if (odd && !allow.trimOdd) null else OddSize.frame(bitmap.width, bitmap.height))
                ?: run {
                    bitmap.recycle()
                    return Prepared.Kept(SkipReason.ODD_SIZE)
                }
            val pixels = HeicDecode.i420(bitmap, w, h)
            bitmap.recycle()
            val upright = exif?.let { ExifBlock.forUpright(it, w, h, resized = odd) ?: return Prepared.Kept(SkipReason.DAMAGED_DETAILS) }
            Prepared.Ready(Frame(pixels, w, h, upright, portrait))
        } catch (e: OutOfMemoryError) {
            Prepared.Kept(SkipReason.TOO_LARGE)
        } catch (e: Exception) {
            Log.w(TAG, "prepare: $id could not be decoded", e)
            Prepared.Kept(SkipReason.UNREADABLE)
        }
    }

    /** Encodes [frame] at [quality] into [out] and checks it: the luma SSIM, or null when it did not come back right. */
    fun encodeChecked(frame: Frame, quality: Int, out: File): Double? {
        codec.encode(frame.pixels, frame.width, frame.height, quality, frame.exif, out)
        return check(out, frame.pixels, frame.width, frame.height)
    }

    /** One sample of the estimate: the HEIC's SSIM and size at [quality], or null when the photo stays a JPG. */
    fun trial(id: Long, quality: Int, allow: Allow, out: File): Pair<Double, Long>? {
        val f = (prepare(id, allow) as? Prepared.Ready)?.frame ?: return null
        return try {
            encodeChecked(f, quality, out)?.let { it to out.length() }
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "trial: $id failed at quality $quality", e)
            null
        } finally {
            out.delete()
        }
    }

    fun convert(id: Long, jpgBytes: Long, preset: QualityPreset, quality: Int, allow: Allow, out: File): Outcome {
        val t0 = SystemClock.elapsedRealtime()
        val frame = when (val p = prepare(id, allow)) {
            is Prepared.Kept -> return Outcome.Kept(p.reason)
            is Prepared.Ready -> p.frame
        }
        val w = frame.width
        val h = frame.height
        val portrait = frame.portrait
        val t2 = SystemClock.elapsedRealtime()
        var q = quality
        var tries = 0
        while (true) {
            tries++
            val check = try {
                encodeChecked(frame, q, out)
            } catch (e: OutOfMemoryError) {
                out.delete()
                return Outcome.Kept(SkipReason.TOO_LARGE)
            } catch (e: Exception) {
                Log.w(TAG, "convert: $id failed at quality $q", e)
                out.delete()
                return Outcome.Kept(SkipReason.FAILED_CHECK)
            }
            val t3 = SystemClock.elapsedRealtime()
            lastTimings = "read+decode ${t2 - t0} ms, encode+check ${t3 - t2} ms ($tries tries), ${w}x$h"
            val ssim = check ?: run {
                out.delete()
                return Outcome.Kept(SkipReason.FAILED_CHECK)
            }
            when (QualityLadder.judge(preset, ssim, out.length(), jpgBytes)) {
                QualityLadder.Check.KEEP_HEIC -> return Outcome.Ready(out, q, ssim, w, h, portrait)
                QualityLadder.Check.TOO_LITTLE_GAIN -> {
                    out.delete()
                    return Outcome.Kept(SkipReason.TOO_LITTLE_GAIN)
                }
                QualityLadder.Check.RETRY_HIGHER -> {
                    val next = if (tries == 1) QualityLadder.retry(q) else null
                    if (next == null) {
                        out.delete()
                        return Outcome.Kept(SkipReason.FAILED_CHECK)
                    }
                    q = next
                }
            }
        }
    }

    /**
     * Decodes the HEIC and compares it with [frame]: null when the size differs or the colour moved (chroma mean
     * difference above [MAX_CHROMA_DIFF]); otherwise the luma SSIM.
     */
    private fun check(heic: File, frame: ByteArray, w: Int, h: Int): Double? {
        val back = HeicDecode.srgb(ImageDecoder.createSource(heic))
        try {
            if (back.width != w || back.height != h) return null
            val again = HeicDecode.i420(back)
            val y = w * h
            val u = PlaneCompare.meanAbsDiff(frame, again, y, y + y / 4)
            val v = PlaneCompare.meanAbsDiff(frame, again, y + y / 4, frame.size)
            if (u > MAX_CHROMA_DIFF || v > MAX_CHROMA_DIFF) return null
            return PlaneCompare.ssim(frame, again, w, h)
        } finally {
            back.recycle()
        }
    }

    companion object {
        private const val TAG = "HeicConvert"
        const val MAX_CHROMA_DIFF = 3.0
    }
}

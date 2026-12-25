package com.markfoundry.gallery.convert

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.actions.BackupState
import com.markfoundry.gallery.actions.OpenSource
import com.markfoundry.gallery.actions.OriginalBackups
import com.markfoundry.gallery.actions.PfdSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.edit.FeatureDetector
import com.markfoundry.gallery.edit.Saver
import java.io.File

/**
 * What the single-photo tools read of a JPG before anything is made: its row, its first 256 KB and last 64 KB (the bulk
 * tool's file check, kept whole instead of stopping at the first reason), the phone's limits. Nothing is decoded.
 */
class SingleInspector(context: Context) {
    private val app = context.applicationContext

    val canReadLocation: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun uri(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id).let { if (canReadLocation) MediaStore.setRequireOriginal(it) else it }

    private fun open(id: Long): OpenSource? = runCatching { app.contentResolver.openFileDescriptor(uri(id), "r")?.let(::PfdSource) }.getOrNull()

    /** The facts for [item]. */
    fun facts(item: MediaItem): SingleRules.Facts {
        val file = open(item.id)?.use { src ->
            val info = JpegStructure.read(src)
            val block = info?.let { ExifBlock.extract(src, it) }
            val head = src.read(0, FeatureDetector.HEAD_BYTES)
            val tail = src.read((src.size - FeatureDetector.TAIL_BYTES).coerceAtLeast(0), FeatureDetector.TAIL_BYTES)
            SkipRules.FileFacts(info, FeatureDetector.detect(head, tail), SamsungTrailer.read(src), block?.let(ExifBlock::facts), block != null)
        }
        val budget = HeicBudget.pixels(Runtime.getRuntime().maxMemory(), DecodeBudget.forTotalMemory(Saver.totalMemory(app)))
        val heic = if (heicExists(item)) setOf(SkipRules.heicKey(item.relativePath, item.name)) else emptySet()
        return SingleRules.Facts(item, file, canReadLocation, budget, keptBackups(), heic)
    }

    /** A HEIC of the JPG's name is in its folder (hidden, pending and trashed rows count: MediaStore would rename ours). */
    private fun heicExists(item: MediaItem): Boolean {
        val want = SingleNames.heic(item.name)
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(item.relativePath, want))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        return runCatching {
            app.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), args, null)
                ?.use { c ->
                    var found = false
                    // LIKE reads "_" as any character: the name is compared again here.
                    while (c.moveToNext() && !found) found = c.getString(0).equals(want, ignoreCase = true)
                    found
                }
        }.getOrNull() ?: false
    }

    private fun keptBackups(): Set<Long> = KeptBackups.ids(app)
}

/** Photos replaced within the hour, whose original the editor's Undo still needs (read only: its own store deletes the expired ones). */
object KeptBackups {
    fun ids(context: Context): Set<Long> {
        val now = System.currentTimeMillis()
        val backups = OriginalBackups(File(context.applicationContext.noBackupFilesDir, OriginalBackups.DIR))
        return backups.dir.listFiles()?.mapNotNull { f -> f.name.removeSuffix(".orig").takeIf { f.name.endsWith(".orig") }?.toLongOrNull() }
            ?.filterTo(HashSet()) { id -> backups.note(id)?.let { it.state == BackupState.KEPT && now - it.atMs in 0 until OriginalBackups.KEEP_MS } == true }
            ?: emptySet()
    }
}

/**
 * One JPG to one checked HEIC in the cache for a photo the owner chose (plan g, steps 1 and 2), where the bulk tool's
 * skip reasons that [SingleRules] turned into warnings no longer stop it: the same read and decode as [PhotoConverter]
 * (sRGB, upright, `setRequireOriginal`), an odd size is trimmed by a pixel row or column, and the same per-photo check
 * ([PhotoConverter.encodeChecked], [QualityLadder.judge], one retry higher). Nothing in the library is touched.
 */
class SingleConverter(context: Context, private val codec: HeicCodec) {
    private val app = context.applicationContext
    private val converter = PhotoConverter(app, codec)

    sealed interface Result {
        /**
         * [vivid]: colours outside sRGB were toned down (more than 1 % of the photo). [gainmap]: the decoder found an Ultra HDR gain map
         * the HEIC does not carry, whether or not the file's XMP said so.
         */
        class Ready(val file: File, val quality: Int, val ssim: Double, val width: Int, val height: Int, val vivid: Boolean, val gainmap: Boolean = false) : Result

        /** The JPG stays; [heicBytes] is what the HEIC would have been when it was made (the "would not get smaller" number). */
        class Stays(val reason: SkipReason, val heicBytes: Long? = null) : Result
    }

    private val canReadLocation get() = converter.canReadLocation

    private fun readUri(id: Long): Uri = converter.uriOf(id).let { if (canReadLocation) MediaStore.setRequireOriginal(it) else it }

    /**
     * Converts [id] at [preset]'s start quality into [out]. [accepted]: the warnings the owner ticked (they decide
     * whether bytes after the picture are explained). A photo whose colours need toning down, or whose decoder finds a gain map the
     * detector missed, is converted and reported as [Result.Ready.vivid] / [Result.Ready.gainmap]; [requireVividAccepted] turns
     * either into a stay when the owner did not accept it.
     */
    fun convert(id: Long, jpgBytes: Long, preset: QualityPreset, accepted: Set<SkipReason>, requireVividAccepted: Boolean, out: File): Result {
        val src = runCatching { app.contentResolver.openFileDescriptor(readUri(id), "r")?.let(::PfdSource) }.getOrNull() ?: return Result.Stays(SkipReason.UNREADABLE)
        // The choices of the bulk tool, as the owner made them for this photo (an estimate takes the gain map as ticked and reports it).
        val allow = Allow(portraits = true, ultraHdr = SkipReason.ULTRA_HDR in accepted || !requireVividAccepted, extraImages = SkipReason.EXTRA_IMAGES in accepted, trimOdd = SkipReason.ODD_SIZE in accepted)
        val exif: ByteArray?
        src.use {
            val info = JpegStructure.read(it) ?: return Result.Stays(SkipReason.UNREADABLE)
            if (!SingleRules.explainsTrailingData(accepted)) {
                // The pictures the multi-picture index lists and the owner accepted to drop (MpfImages) explain their bytes.
                val features = FeatureDetector.detect(it.read(0, FeatureDetector.HEAD_BYTES), it.read((it.size - FeatureDetector.TAIL_BYTES).coerceAtLeast(0), FeatureDetector.TAIL_BYTES))
                PreparePlan.afterFile(it.size, JpegStructure.imageEnd(it, info), SamsungTrailer.read(it), info, features.ultraHdr, allow)?.let { r -> return Result.Stays(r) }
            }
            exif = ExifBlock.extract(it, info)
        }
        val gamut = runCatching { HeicDecode.outOfGamut { ImageDecoder.createSource(app.contentResolver, readUri(id)) } }.getOrElse { return Result.Stays(SkipReason.UNREADABLE) }
        val vivid = gamut > HeicDecode.GAMUT_LIMIT
        if (vivid && requireVividAccepted && SkipReason.VIVID_COLOURS !in accepted) return Result.Stays(SkipReason.VIVID_COLOURS)
        var gainmap = false
        val frame = try {
            val prep = prepared(id, exif, allow)
            gainmap = prep.gainmap
            when (val p = prep.outcome) {
                is PhotoConverter.Prepared.Kept -> return Result.Stays(p.reason)
                is PhotoConverter.Prepared.Ready -> p.frame
            }
        } catch (e: OutOfMemoryError) {
            return Result.Stays(SkipReason.TOO_LARGE)
        } catch (e: Exception) {
            Log.w(TAG, "convert: $id could not be decoded", e)
            return Result.Stays(SkipReason.UNREADABLE)
        }
        var q = preset.start
        var tries = 0
        while (true) {
            tries++
            val ssim = try {
                converter.encodeChecked(frame, q, out, preset)
            } catch (e: OutOfMemoryError) {
                out.delete()
                return Result.Stays(SkipReason.TOO_LARGE)
            } catch (e: Exception) {
                Log.w(TAG, "convert: $id failed at quality $q", e)
                out.delete()
                return Result.Stays(SkipReason.FAILED_CHECK)
            }
            if (ssim == null) {
                out.delete()
                return Result.Stays(SkipReason.FAILED_CHECK)
            }
            when (QualityLadder.judge(preset, ssim, out.length(), jpgBytes)) {
                QualityLadder.Check.KEEP_HEIC -> return Result.Ready(out, q, ssim, frame.width, frame.height, vivid, gainmap)
                QualityLadder.Check.TOO_LITTLE_GAIN -> {
                    val bytes = out.length()
                    out.delete()
                    return Result.Stays(SkipReason.TOO_LITTLE_GAIN, bytes)
                }
                QualityLadder.Check.RETRY_HIGHER -> {
                    val next = if (tries == 1) QualityLadder.retry(q) else null
                    if (next == null) {
                        out.delete()
                        return Result.Stays(SkipReason.FAILED_CHECK)
                    }
                    q = next
                }
            }
        }
    }

    /**
     * The upright sRGB frame of the JPG, an odd side trimmed by one pixel row or column as the bulk tool does ([OddSize]) when
     * [trimOdd] (the owner's tick), with its EXIF patched for it; or why the JPG stays.
     */
    private class Prep(val outcome: PhotoConverter.Prepared, val gainmap: Boolean)

    /**
     * The upright sRGB frame of the JPG as the bulk tool makes it ([PreparePlan.frame]): the decoder says whether a gain map is
     * attached (the HEIC keeps the base picture only), an odd side is trimmed by one pixel row or column when [allow] says so, and the
     * EXIF is patched for the result; or why the JPG stays.
     */
    private fun prepared(id: Long, exif: ByteArray?, allow: Allow): Prep {
        val bitmap = HeicDecode.srgb(ImageDecoder.createSource(app.contentResolver, readUri(id)))
        try {
            val gain = HeicDecode.hasGainmap(bitmap)
            return when (val plan = PreparePlan.frame(bitmap.width, bitmap.height, gain, allow, exif)) {
                is PreparePlan.Frame.Kept -> Prep(PhotoConverter.Prepared.Kept(plan.reason), gain)
                is PreparePlan.Frame.Go -> {
                    if (plan.dropGainmap) HeicDecode.dropGainmap(bitmap)
                    val pixels = HeicDecode.i420(bitmap, plan.width, plan.height)
                    Prep(PhotoConverter.Prepared.Ready(PhotoConverter.Frame(pixels, plan.width, plan.height, plan.exif, portrait = false)), gain)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "SingleConvert"
    }
}

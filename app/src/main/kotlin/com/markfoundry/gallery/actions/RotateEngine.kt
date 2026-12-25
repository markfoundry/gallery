package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import java.io.File

/** What a write did, so the screen can say it in one snackbar (design 5.46). */
enum class WriteResult { DONE, COPIED, CANCELLED, FAILED }

/** A rotate's [result], and for [WriteResult.COPIED] the folder the rotated copy landed in ([copyPath], MediaStore's RELATIVE_PATH). */
class RotatedAt(val result: WriteResult, val copyPath: String?)

/** What the rotate needs from the phone (MediaStore, the cache, ExifInterface), or a fake in tests. */
interface RotatePort {
    /** ACCESS_MEDIA_LOCATION: [open] and [copyToTemp] give the original bytes. Without it the rotate is a copy. */
    val canReadLocation: Boolean

    fun open(item: MediaItem): OpenSource?

    /** An exact copy of the original in the app's cache, or null. The caller deletes it. */
    fun copyToTemp(item: MediaItem): File?

    /** The platform's own reader agrees that [file] has Orientation [expected] (ExifInterface on the phone). */
    fun platformOrientation(file: File): Int?

    /**
     * Writes [patch] into the original: direct with media management, else after the system's write dialog. Before
     * writing it checks the original still holds [JpegOrientation.Patch.old] there; it syncs to disk after.
     */
    suspend fun writeInPlace(item: MediaItem, offset: Long, expected: ByteArray, bytes: ByteArray): WriteResult

    /** Sets Orientation [orientation] on [file] (ExifInterface), for a JPEG that has no Orientation entry yet. */
    fun addOrientation(file: File, orientation: Int): Boolean

    /** Saves [file] as a new photo next to [item] (name "..._rotated.jpg"). */
    fun saveCopy(item: MediaItem, file: File): Boolean

    /** Decodes, turns and saves a JPEG copy: for HEIC, PNG, WebP and the rest (not lossless). */
    fun reencodedCopy(item: MediaItem, degrees: Int): Boolean
}

/**
 * The viewer's Rotate (design 5.7; review P1 #7). Kept as a lossless in-place change of a JPEG's EXIF Orientation
 * (owner decision pending, see the report), but made crash-safe:
 * 1. Plan the change from the original: exactly 2 bytes inside the EXIF block ([JpegOrientation.plan]).
 * 2. Copy the original to a temp file, write the 2 bytes there and verify the copy: the platform reads the new
 *    orientation, nothing else differs, the image data hash is the same.
 * 3. Only then write those same 2 bytes into the original (direct write, else the system dialog). A 2-byte write
 *    inside one block cannot leave half a file; the original is checked again afterwards and the old value is put
 *    back if the check fails.
 * A JPEG without an inline Orientation, or with location the app cannot read (no ACCESS_MEDIA_LOCATION: its bytes
 * are not the original's), is saved as a lossless rotated copy; other formats as a re-encoded JPEG copy. The
 * original is never rewritten as a whole.
 */
class RotateEngine(private val port: RotatePort) {
    suspend fun rotate(item: MediaItem, degrees: Int): WriteResult {
        if (!item.mime.equals("image/jpeg", ignoreCase = true)) {
            return if (port.reencodedCopy(item, degrees)) WriteResult.COPIED else WriteResult.FAILED
        }
        val (plan, pixels) = port.open(item)?.use { JpegOrientation.plan(it, degrees) to JpegOrientation.pixelHash(it) }
            ?: return WriteResult.FAILED
        if (pixels == null) return WriteResult.FAILED
        val temp = port.copyToTemp(item) ?: return WriteResult.FAILED
        try {
            if (plan == null || !port.canReadLocation) return losslessCopy(item, temp, plan, degrees, pixels)
            applyPatches(temp, listOf(Patch(plan.offset, plan.bytes)))
            if (!verified(item, temp, plan, pixels)) return WriteResult.FAILED
            val written = port.writeInPlace(item, plan.offset, plan.old, plan.bytes)
            if (written != WriteResult.DONE) return written
            if (originalIsRotated(item, plan, pixels)) return WriteResult.DONE
            // The original does not read back as planned: put the old value back.
            port.writeInPlace(item, plan.offset, plan.bytes, plan.old)
            return WriteResult.FAILED
        } finally {
            temp.delete()
        }
    }

    /** The temp copy changed only at the 2 bytes, keeps its image data, and the platform reads the new value. */
    private fun verified(item: MediaItem, temp: File, plan: JpegOrientation.Patch, pixels: String): Boolean {
        val same = port.open(item)?.use { original ->
            FileSource(temp).use { copy -> JpegOrientation.differsOnlyAt(original, copy, plan.offset, plan.bytes.size) }
        } == true
        val hash = FileSource(temp).use { JpegOrientation.pixelHash(it) }
        return same && hash == pixels && port.platformOrientation(temp) == plan.to
    }

    private fun originalIsRotated(item: MediaItem, plan: JpegOrientation.Patch, pixels: String): Boolean =
        port.open(item)?.use { JpegOrientation.find(it)?.value == plan.to && JpegOrientation.pixelHash(it) == pixels } == true

    private fun losslessCopy(item: MediaItem, temp: File, plan: JpegOrientation.Patch?, degrees: Int, pixels: String): WriteResult {
        val to = plan?.to ?: JpegOrientation.rotated(1, degrees)
        val ok = if (plan != null) {
            applyPatches(temp, listOf(Patch(plan.offset, plan.bytes)))
            true
        } else {
            port.addOrientation(temp, to)
        }
        // Adding the tag rewrites the copy's EXIF block, never its image data.
        val hash = FileSource(temp).use { JpegOrientation.pixelHash(it) }
        if (!ok || hash != pixels || port.platformOrientation(temp) != to) return WriteResult.FAILED
        return if (port.saveCopy(item, temp)) WriteResult.COPIED else WriteResult.FAILED
    }
}

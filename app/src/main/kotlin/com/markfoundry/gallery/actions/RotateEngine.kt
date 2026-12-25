package com.markfoundry.gallery.actions

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.FormatSniffer
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What a write did, so the screen can say it in one snackbar (design 5.46). */
enum class WriteResult { DONE, COPIED, CANCELLED, FAILED }

/** The formats a rotate can write again by encoding ([RotatePort.encoder]). JPEG only for the copy the user asked for by name. */
enum class ReencodeFormat(val extension: String, val mime: String) {
    JPEG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    WEBP_LOSSLESS("webp", "image/webp"),
    WEBP_LOSSY("webp", "image/webp"),
    HEIC("heic", "image/heic"),
}

/** The turned picture of one photo, ready to encode at a chosen quality (the decode happens once). Close it after the last [encode]. */
interface RotateEncoder : Closeable {
    /** The turned picture as a file in the app's cache (EXIF carried over), or null when the encoder failed. The caller deletes it. */
    fun encode(quality: Int): File?
}

/**
 * What a rotate did, in words for the snackbar. [offer] is set only when nothing that keeps the file's format worked
 * and a JPEG copy is the one way left: the screen asks, and only a yes calls [RotateEngine.rotateAsJpegCopy].
 */
class RotateOutcome(
    val result: WriteResult,
    val message: String,
    val offer: RotateText.Offer? = null,
    /** The original may differ from what it was (a write that could not be put back): the screen must reload it. */
    val fileMayHaveChanged: Boolean = false,
    /** For a [WriteResult.COPIED]: the folder the copy really landed in (MediaStore's RELATIVE_PATH), for the "not blurred" note. */
    val copyPath: String? = null,
) {
    /** The same outcome with the folder a rotated copy landed in (blurfix2): only a copy has one. */
    fun landedIn(path: String?): RotateOutcome =
        if (result == WriteResult.COPIED && path != null) RotateOutcome(result, message, offer, fileMayHaveChanged, path) else this
}

/** What the rotate needs from the phone (MediaStore, the cache, ExifInterface, the decoders), or a fake in tests. */
interface RotatePort {
    /** ACCESS_MEDIA_LOCATION: [open] and [copyToTemp] give the original bytes. Without it the rotate is a copy. */
    val canReadLocation: Boolean

    fun open(item: MediaItem): OpenSource?

    /** An exact copy of the original in the app's cache, or null. The caller deletes it. */
    fun copyToTemp(item: MediaItem): File?

    /** The Orientation the platform's own reader (ExifInterface on the phone) finds in [file], a JPEG or a HEIC; null when it cannot read it. */
    fun platformOrientation(file: File): Int?

    /**
     * Writes every patch into the original in one go, in order ([PatchWrite]): after checking that the file is still
     * [snapshotSize] bytes long and that each patch still reads back its old bytes whole; a write that fails puts
     * the earlier ones (and itself) back. Straight through with media management, else after the system's write dialog.
     * The JPEG's 2 Orientation bytes go through here too ([snapshotSize] is then the length of the file that was checked).
     */
    suspend fun writePatches(item: MediaItem, patches: List<HeifRotate.Patch>, snapshotSize: Long): WriteResult

    /**
     * Keeps a note of the write about to be made ([RotateJournal]) before its first byte, so a write the app dies in can be
     * put right at the next rotate of [item]. Throws when the note cannot be kept: nothing is written then.
     */
    fun journalBegin(item: MediaItem, snapshotSize: Long, patches: List<HeifRotate.Patch>)

    /** The write of [item] is finished or was put back: the note goes. */
    fun journalEnd(item: MediaItem)

    /** The note of a write on [item] that never ended, or null. */
    fun journalPending(item: MediaItem): RotateJournal.Entry?

    /** The phone's decode budget in pixels ([com.markfoundry.gallery.edit.DecodeBudget]): the size a JPEG copy of a big photo is shrunk to fit. */
    fun decodeBudget(): Long

    /** Sets Orientation [orientation] on [file] (ExifInterface), for a JPEG that has no Orientation entry yet. */
    fun addOrientation(file: File, orientation: Int): Boolean

    /** Saves [file] as a new photo next to [item] (name "..._rotated.jpg"). */
    fun saveCopy(item: MediaItem, file: File): Boolean

    /** Saves [file] as a new photo next to [item] named "<stem>_rotated.[extension]", typed [mime]. */
    fun saveCopyAs(item: MediaItem, file: File, mime: String, extension: String): Boolean

    /** What the phone's decoder shows of [file], or null when it does not decode it. */
    fun decodeProbe(file: File): DecodeProbe?

    /** An encoder for [item] turned [degrees] in [format]; null when the photo cannot be decoded or this phone cannot write [format]. */
    fun encoder(item: MediaItem, degrees: Int, format: ReencodeFormat): RotateEncoder?

    /** Decodes, turns and saves a JPEG copy: only when the user asked for it by name (not lossless). */
    fun reencodedCopy(item: MediaItem, degrees: Int): Boolean
}

/**
 * The viewer's Rotate (design 5.7; review P1 #7; owner report 12-25: a rotated HEIC doubled in size and became a JPG).
 * The rule: a rotate keeps the file's format and its size class, and it is JPEG only when the owner asks for it.
 *
 * - **JPEG** is turned in place by changing its EXIF Orientation, 2 bytes, verified on a temp copy first ([JpegOrientation]).
 * - **HEIC and HEIF** are turned by their container's `irot` property, no re-encode ([HeifRotate]): in place when every
 *   item that must turn has its own `irot` (a byte each), else as a rebuilt copy named `<stem>_rotated.heic`. A file the
 *   reader does not fully understand is re-encoded as HEIC at a quality that lands near its size, never above 1.3x.
 * - **PNG and WebP** are decoded, turned and written in the same format as a `_rotated` copy (lossless stays lossless).
 * - **Animated** files (GIF, APNG, animated WebP, HEIC sequences) are not rotated; **AVIF**, BMP and others the phone
 *   cannot write again are offered as a JPEG copy, which is made only after the user says yes ([rotateAsJpegCopy]).
 * Every write is checked first: the result must read, hold the same item bytes, and the phone's own decoder must show
 * the original turned the way asked ([DecodeProbe]). A JPEG or HEIC original is written only after that, and put back
 * if it does not read back. The original is never rewritten as a whole.
 */
class RotateEngine(private val port: RotatePort, private val log: (where: String, e: Throwable) -> Unit = { _, _ -> }) {
    suspend fun rotate(item: MediaItem, degrees: Int): WriteResult = rotateOutcome(item, degrees).result

    /** Never throws (a full disk, a file that vanished, an out-of-memory): the outcome is then the plain failure. */
    suspend fun rotateOutcome(item: MediaItem, degrees: Int): RotateOutcome = guarded { rotateChecked(item, degrees) }

    private suspend fun guarded(block: suspend () -> RotateOutcome): RotateOutcome = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("rotate", e)
        failed()
    } catch (e: OutOfMemoryError) {
        log("rotate", e)
        failed()
    }

    private suspend fun rotateChecked(item: MediaItem, degrees: Int): RotateOutcome {
        repairInterrupted(item)?.let { return it }
        val head = port.open(item)?.use { it.read(0, FormatSniffer.HEAD_BYTES) } ?: return failed()
        return when (val strategy = RotateRules.strategy(head, item.mime)) {
            RotateStrategy.Jpeg -> jpeg(item, degrees)
            RotateStrategy.Heif -> heif(item, degrees)
            RotateStrategy.Png -> reencode(item, degrees, strategy, ReencodeFormat.PNG)
            is RotateStrategy.Webp -> reencode(item, degrees, strategy, if (strategy.lossless) ReencodeFormat.WEBP_LOSSLESS else ReencodeFormat.WEBP_LOSSY)
            is RotateStrategy.Blocked -> RotateOutcome(WriteResult.FAILED, strategy.reason)
            is RotateStrategy.JpegOnRequest -> offer(item, strategy.format, strategy.why)
        }
    }

    /** The JPEG copy the user asked for after a [RotateText.OfferKind.JPEG_COPY] offer. */
    suspend fun rotateAsJpegCopy(item: MediaItem, degrees: Int): RotateOutcome = guarded {
        if (port.reencodedCopy(item, degrees)) RotateOutcome(WriteResult.COPIED, copySaved("JPEG")) else failed()
    }

    /** The re-encoded HEIC copy the user asked for after a [RotateText.OfferKind.HEIC_COPY] offer. */
    suspend fun rotateAsHeicCopy(item: MediaItem, degrees: Int): RotateOutcome = guarded {
        reencode(item, degrees, RotateStrategy.Heif, ReencodeFormat.HEIC)
    }

    private fun copySaved(format: String) = RotateText.copySaved(format, port.canReadLocation)

    private fun failed() = RotateOutcome(WriteResult.FAILED, RotateText.failed())

    /** The JPEG copy offered by name, with the smaller size it will have when the photo is too big to decode whole. */
    private fun offer(item: MediaItem, format: String, why: String): RotateOutcome {
        val (w, h) = item.width to item.height
        val sample = if (w > 0 && h > 0) RotateRules.jpegSampleSize(w, h, port.decodeBudget()) else 1
        val shrink = if (sample > 1) RotateText.Shrink(w, h, w / sample, h / sample) else null
        return RotateOutcome(WriteResult.FAILED, why, RotateText.offer(format, why, shrink))
    }

    // JPEG ---------------------------------------------------------------------------------------------------

    private suspend fun jpeg(item: MediaItem, degrees: Int): RotateOutcome {
        val (plan, pixels) = port.open(item)?.use { JpegOrientation.plan(it, degrees) to JpegOrientation.pixelHash(it) } ?: return failed()
        if (pixels == null) return failed()
        val temp = port.copyToTemp(item) ?: return failed()
        try {
            if (plan == null || !port.canReadLocation) return losslessCopy(item, temp, plan, degrees, pixels)
            applyPatches(temp, listOf(Patch(plan.offset, plan.bytes)))
            if (!verified(item, temp, plan, pixels)) return failed()
            // The temp copy is the file that was checked: the original must still be that long, and hold the old bytes, when written.
            val patch = HeifRotate.Patch(plan.offset, plan.old, plan.bytes)
            return commit(item, listOf(patch), temp.length(), "JPEG") { originalIsRotated(item, plan, pixels) }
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

    private fun losslessCopy(item: MediaItem, temp: File, plan: JpegOrientation.Patch?, degrees: Int, pixels: String): RotateOutcome {
        val to = plan?.to ?: JpegOrientation.rotated(1, degrees)
        val ok = if (plan != null) {
            applyPatches(temp, listOf(Patch(plan.offset, plan.bytes)))
            true
        } else {
            port.addOrientation(temp, to)
        }
        // Adding the tag rewrites the copy's EXIF block, never its image data.
        val hash = FileSource(temp).use { JpegOrientation.pixelHash(it) }
        if (!ok || hash != pixels || port.platformOrientation(temp) != to) return failed()
        return if (port.saveCopy(item, temp)) RotateOutcome(WriteResult.COPIED, copySaved("JPEG")) else failed()
    }

    // HEIC and HEIF ----------------------------------------------------------------------------------------------

    private suspend fun heif(item: MediaItem, degrees: Int): RotateOutcome {
        val temp = port.copyToTemp(item) ?: return failed()
        try {
            // One snapshot of the file for the plan, the checks and the copy.
            val plan = FileSource(temp).use { HeifRotate.plan(it, degrees) }
            if (plan is HeifRotate.Plan.Refused) {
                if (plan.reason == HeifLayout.SEQUENCE) return RotateOutcome(WriteResult.FAILED, "HEIC image sequences can't be rotated here: only the first frame would be kept.")
                // Never a weaker copy on its own: the user is told what the encode loses and says yes first.
                log("heif", HeifUnsupported(plan.reason))
                return RotateOutcome(WriteResult.FAILED, "${AppInfo.NAME} can't turn this HEIC by its rotation flag.", RotateText.heicOffer(port.canReadLocation))
            }
            plan as HeifRotate.Plan.Ok
            // What the phone shows of the original: if it shows nothing, a turned file cannot be checked either.
            val shown = port.decodeProbe(temp) ?: return failed()
            val expected = shown.turned(degrees)
            return if (plan is HeifRotate.Plan.InPlace && port.canReadLocation) heifInPlace(item, temp, plan, expected) else heifCopy(item, temp, plan, expected)
        } finally {
            temp.delete()
        }
    }

    private suspend fun heifInPlace(item: MediaItem, temp: File, plan: HeifRotate.Plan.InPlace, expected: DecodeProbe): RotateOutcome {
        val before = File(temp.parentFile, "rotate-before-${System.nanoTime()}.${temp.extension}")
        try {
            // The checked file is a patched copy; the untouched snapshot is what it is compared with.
            temp.copyTo(before)
            applyPatches(temp, plan.patches.map { Patch(it.offset, it.bytes) })
            if (!checked(before, temp, plan, expected, TOLERANCE_LOSSLESS)) return failed()
            return commit(item, plan.patches, before.length(), "HEIC") { port.open(item)?.use { now -> FileSource(temp).use { identical(now, it) } } == true }
        } finally {
            before.delete()
        }
    }

    /**
     * Writes [patches] into the original ([RotatePort.writePatches]: strict, undone by itself when a write fails) and asks
     * [readsBack] whether the original now is the file that was checked. Anything but that (the write broke, was refused,
     * or does not read back, an out-of-memory included) looks at what is there and puts back what landed, so a turned
     * thumbnail never stays next to an old Exif value. If the caller goes away (cancelled) after bytes may have landed,
     * they are put back before it lets go. The put-back is never cut short.
     */
    private suspend fun commit(item: MediaItem, patches: List<HeifRotate.Patch>, snapshotSize: Long, format: String, readsBack: () -> Boolean): RotateOutcome {
        // A note of what is about to change, kept before the first byte: no note, no write.
        try {
            port.journalBegin(item, snapshotSize, patches)
        } catch (e: Exception) {
            log("journal", e)
            return failed()
        }
        val written = try {
            port.writePatches(item, patches, snapshotSize)
        } catch (e: CancellationException) {
            if (withContext(NonCancellable) { putBack(item, patches, snapshotSize) }) endJournal(item)
            throw e
        } catch (e: Throwable) {
            log("write", e)
            WriteResult.FAILED
        }
        if (written == WriteResult.DONE) {
            val same = try {
                readsBack()
            } catch (e: Throwable) {
                log("read back", e)
                false
            }
            if (same) {
                endJournal(item)
                return RotateOutcome(WriteResult.DONE, RotateText.rotatedInPlace(format))
            }
        }
        val restored = withContext(NonCancellable) { putBack(item, patches, snapshotSize) }
        // Not put back: the note stays, and the next rotate of this photo tries again.
        if (!restored) return RotateOutcome(WriteResult.FAILED, RotateText.notRestored(), fileMayHaveChanged = true)
        endJournal(item)
        return if (written == WriteResult.CANCELLED) RotateOutcome(written, "") else failed()
    }

    /**
     * True when every patched range of the original holds its old bytes again. Ranges that hold the new bytes, or a mix
     * of old and new (a write that stopped half way), are written back; ranges that hold anything else were changed by
     * someone else and are left alone.
     */
    private suspend fun putBack(item: MediaItem, patches: List<HeifRotate.Patch>, snapshotSize: Long): Boolean {
        val now = readRanges(item, patches) ?: return false
        val restore = ArrayList<HeifRotate.Patch>()
        for ((i, p) in patches.withIndex()) {
            val cur = now[i]
            if (cur.contentEquals(p.old)) continue
            if (cur.size == p.old.size && cur.indices.all { cur[it] == p.old[it] || cur[it] == p.bytes[it] }) {
                restore += HeifRotate.Patch(p.offset, cur, p.old)
            }
        }
        return restore.isEmpty() || writeBack(item, restore.asReversed(), snapshotSize)
    }

    /** Writes [restore] (each patch's `bytes` over what is there) and reads it back. */
    private suspend fun writeBack(item: MediaItem, restore: List<HeifRotate.Patch>, snapshotSize: Long): Boolean {
        val written = try {
            port.writePatches(item, restore, snapshotSize)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log("put back", e)
            WriteResult.FAILED
        }
        if (written != WriteResult.DONE) return false
        val after = readRanges(item, restore) ?: return false
        return restore.indices.all { after[it].contentEquals(restore[it].bytes) }
    }

    private fun endJournal(item: MediaItem) {
        try {
            port.journalEnd(item)
        } catch (e: Exception) {
            log("journal end", e)
        }
    }

    /**
     * A write on [item] that the app was killed in leaves a note ([RotateJournal]). Looked at before any rotate of the
     * photo: ranges that hold a mix of old and new bytes go back to the old ones, so the file is whole again (its
     * thumbnail and picture turn alike) before the new rotate plans on it. A write that did finish (every range new) is
     * never undone; a range that holds anything else is somebody else's change and is left alone. Null: go on with the
     * rotate; an outcome: the photo could not be put right, say so.
     */
    private suspend fun repairInterrupted(item: MediaItem): RotateOutcome? {
        val entry = try {
            port.journalPending(item)
        } catch (e: Exception) {
            log("journal", e)
            null
        } ?: return null
        val size = port.open(item)?.use { it.size } ?: return null
        if (size != entry.snapshotSize) {
            endJournal(item)
            return null
        }
        val now = readRanges(item, entry.patches) ?: return null
        val half = RotateJournal.verdict(entry, now) as? RotateJournal.Verdict.Half
        if (half != null && !withContext(NonCancellable) { writeBack(item, half.restore, entry.snapshotSize) }) {
            return RotateOutcome(WriteResult.FAILED, RotateText.notRestored(), fileMayHaveChanged = true)
        }
        endJournal(item)
        return null
    }

    private fun readRanges(item: MediaItem, patches: List<HeifRotate.Patch>): List<ByteArray>? = try {
        port.open(item)?.use { src -> patches.map { src.read(it.offset, it.old.size) } }
    } catch (e: Throwable) {
        log("read ranges", e)
        null
    }

    private fun heifCopy(item: MediaItem, snapshot: File, plan: HeifRotate.Plan.Ok, expected: DecodeProbe): RotateOutcome {
        val out = File(snapshot.parentFile, "rotate-out-${System.nanoTime()}.heic")
        try {
            when (plan) {
                is HeifRotate.Plan.InPlace -> {
                    snapshot.copyTo(out)
                    applyPatches(out, plan.patches.map { Patch(it.offset, it.bytes) })
                }
                is HeifRotate.Plan.Copy -> FileOutputStream(out).use { os -> FileSource(snapshot).use { plan.write(it, os) } }
            }
            if (!checked(snapshot, out, plan, expected, TOLERANCE_LOSSLESS)) return failed()
            val (extension, mime) = RotateRules.heifCopyKind(item.name)
            return if (port.saveCopyAs(item, out, mime, extension)) {
                RotateOutcome(WriteResult.COPIED, copySaved("HEIC"))
            } else {
                failed()
            }
        } finally {
            out.delete()
        }
    }

    /** [after] reads, holds what [plan] says, and the phone's decoder shows it as [expected]. */
    private fun checked(before: File, after: File, plan: HeifRotate.Plan.Ok, expected: DecodeProbe, tolerance: Int): Boolean {
        val problem = FileSource(before).use { b -> FileSource(after).use { a -> HeifRotate.verify(b, a, plan) } }
        if (problem != null) return false
        // The phone's own Exif reader must see the new Orientation too (as the JPEG path asks of ExifInterface).
        plan.expect.exifOrientation?.let { if (port.platformOrientation(after) != it) return false }
        return port.decodeProbe(after)?.agrees(expected, tolerance) == true
    }

    private fun identical(a: ByteSource, b: ByteSource, block: Int = 1 shl 20): Boolean {
        if (a.size != b.size) return false
        var pos = 0L
        while (pos < a.size) {
            val x = a.read(pos, block)
            val y = b.read(pos, block)
            if (x.isEmpty() || !x.contentEquals(y)) return false
            pos += x.size
        }
        return true
    }

    // PNG, WebP and the HEIC fallback ------------------------------------------------------------------------------

    /** Decodes the photo, turns it and writes it again in its own format; the copy must stay within [RotateRules.MAX_SIZE_RATIO]. */
    private fun reencode(item: MediaItem, degrees: Int, strategy: RotateStrategy, format: ReencodeFormat): RotateOutcome {
        val name = RotateRules.nameOf(strategy)
        val source = port.open(item)?.use { it.size } ?: return failed()
        val temp = port.copyToTemp(item) ?: return failed()
        val shown = try {
            port.decodeProbe(temp)
        } finally {
            temp.delete()
        } ?: return failed()
        val expected = shown.turned(degrees)
        val encoder = port.encoder(item, degrees, format) ?: return offer(item, name, "${AppInfo.NAME} could not turn this $name photo without changing its format.")
        encoder.use {
            val lossy = format == ReencodeFormat.WEBP_LOSSY || format == ReencodeFormat.HEIC
            val found: File? = if (lossy) {
                val (start, low, high) = if (format == ReencodeFormat.HEIC) HEIC_QUALITY else WEBP_QUALITY
                SizeSearch.find(
                    source, start, low, high,
                    encode = { q -> encoder.encode(q)?.let { it.length() to it } },
                    discard = { it.delete() },
                )?.value
            } else {
                encoder.encode(LOSSLESS_QUALITY)?.takeIf { f -> RotateRules.withinCap(f.length(), source).also { if (!it) f.delete() } }
            }
            if (found == null) return offer(item, name, "A rotated $name copy would come out much bigger than this photo.")
            try {
                val tolerance = if (lossy) TOLERANCE_LOSSY else TOLERANCE_LOSSLESS
                if (port.decodeProbe(found)?.agrees(expected, tolerance) != true) return offer(item, name, "The rotated $name copy did not come out right.")
                val (extension, mime) = if (format == ReencodeFormat.HEIC) RotateRules.heifCopyKind(item.name) else format.extension to format.mime
                val saved = port.saveCopyAs(item, found, mime, extension)
                return if (saved) RotateOutcome(WriteResult.COPIED, copySaved(name)) else failed()
            } finally {
                found.delete()
            }
        }
    }

    private companion object {
        /** Quality ranges for the size search: (first try, lowest, highest). */
        val HEIC_QUALITY = Triple(80, 40, 95)
        val WEBP_QUALITY = Triple(80, 40, 98)
        const val LOSSLESS_QUALITY = 100

        /**
         * The coarse pictures may differ this much on average (0..255). Cell edges fall on different pixels once the
         * picture is turned, so even a lossless turn differs a little along sharp edges; a wrong turn differs by far more.
         */
        const val TOLERANCE_LOSSLESS = 14
        const val TOLERANCE_LOSSY = 24
    }
}

package com.markfoundry.gallery.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.data.DateResolver.wallClockMs
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One photo the library index wants the EXIF date of, as the index knew it when it asked. */
/** [untyped]: the row is MEDIA_TYPE_NONE and read through the Files table ([MediaItem.untyped]). */
data class ExifJob(val id: Long, val mime: String, val modifiedSec: Long, val sizeBytes: Long, val untyped: Boolean = false)

/** What reading [job] gave: the date, NONE (no usable date), or null when the file could not be opened (try later). */
data class ExifResult(val job: ExifJob, val date: ExifDate?)

/** EXIF DateTimeOriginal for the library index (design 5.4, PLAN 4): parsing here, reading in [ExifDateReader]. */
object ExifDates {
    // "2019:07:14 18:42:05"; some writers use dashes or a T, and blank or zero dates mean "not set".
    private val dateTime = Regex("""^\s*(\d{4})[:\-](\d{2})[:\-](\d{2})[ T](\d{2}):(\d{2}):(\d{2})""")
    private val offset = Regex("""^\s*([+-])(\d{2}):?(\d{2})\s*$""")

    /** Still formats ExifInterface reads a capture date from. GIF, BMP and videos have none. */
    fun canHold(mime: String): Boolean =
        // No lowercase copy of the type: this runs for every photo of the library on every Stats count.
        STILL_TYPES.any { mime.equals(it, ignoreCase = true) } || mime.startsWith("image/x-") // DNG and camera raw formats (x-adobe-dng, x-sony-arw, x-canon-cr2, ...)

    private val STILL_TYPES = arrayOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif")

    /** The date in DateTimeOriginal (with OffsetTimeOriginal and SubSecTimeOriginal when present), or NONE. */
    fun parse(original: String?, offsetText: String?, subsec: String?): ExifDate {
        val m = original?.let(dateTime::find) ?: return ExifDate.NONE
        val (y, mo, d, h, mi, s) = m.destructured
        val wall = try {
            LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()).wallClockMs()
        } catch (_: Exception) {
            return ExifDate.NONE
        }
        val millis = subsec?.trim()?.takeWhile(Char::isDigit)?.take(3)?.padEnd(3, '0')?.toIntOrNull() ?: 0
        return ExifDate(ExifState.FOUND, wall + millis, offsetMinutes(offsetText))
    }

    /**
     * What a read that threw leaves (review 1225b, P2 8): null for a passing failure (an I/O error while the file is
     * written or the storage hiccups, no access), tried again at the next start; [ExifDate.NONE] for anything else
     * (damaged metadata, or an `Error` such as running out of memory on a bad file), so the same file is never read
     * again and can never crash every start.
     */
    fun afterFailure(t: Throwable): ExifDate? = when (t) {
        is IOException, is SecurityException -> null
        else -> ExifDate.NONE
    }

    /** "+05:30" as 330, "-0800" as -480; null when absent or not an offset. */
    fun offsetMinutes(text: String?): Int? {
        val m = text?.let(offset::find) ?: return null
        val (sign, hh, mm) = m.destructured
        val minutes = hh.toInt() * 60 + mm.toInt()
        if (hh.toInt() > 18 || mm.toInt() > 59) return null
        return if (sign == "-") -minutes else minutes
    }
}

/**
 * The capture dates of [items] read now, by id, for a date change that must not start from a guess (review 1225b,
 * P2 5): only usable dates, placed in [zone] as the library index places them. Photos the index already read (no date,
 * or one it shows) are skipped. What was read is also handed to the index, so its EXIF step never reads them again.
 * Off the main thread; cancellable between files; [progress] gets the count read so far.
 */
suspend fun ExifDateReader.capturedDates(
    context: Context,
    items: List<MediaItem>,
    zone: ZoneId,
    nowMs: Long,
    progress: (Int) -> Unit = {},
): Map<Long, Long> = withContext(Dispatchers.IO) {
    val index = AppLibraryIndex.get(context)
    val known = index.exifStates(items.map { it.id })
    val out = HashMap<Long, Long>()
    val results = ArrayList<ExifResult>()
    var n = 0
    for (item in items) {
        ensureActive()
        if (known[item.id] == ExifState.UNCHECKED || item.id !in known) {
            val r = read(context, ExifJob(item.id, item.mime, item.modifiedSec, item.sizeBytes, item.untyped))
            results += r
            r.date?.at(zone)?.takeIf { DateResolver.usable(it, nowMs) }?.let { out[item.id] = it }
        }
        progress(++n)
    }
    if (results.isNotEmpty()) index.applyExif(results)
    out
}

/** Reads DateTimeOriginal from the file (only the EXIF block: ExifInterface seeks in the descriptor). Never throws ([ExifDates.afterFailure]). */
object ExifDateReader {
    fun read(context: Context, job: ExifJob): ExifResult {
        val table = if (job.untyped) MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(table, job.id)
        val date = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                val exif = ExifInterface(fd.fileDescriptor)
                ExifDates.parse(
                    exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                    exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                    exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL),
                )
            }
        } catch (t: Throwable) {
            ExifDates.afterFailure(t)
        }
        return ExifResult(job, date)
    }
}

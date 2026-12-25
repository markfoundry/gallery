package com.markfoundry.gallery.edit

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Something the user should know about a saved copy. [text] is the line the editor shows. */
enum class SaveNote(val text: String) {
    SAVED_AS_JPEG("The copy is saved as JPEG."),
    HDR_DROPPED("This edit drops the HDR effect."),
    MOTION_DROPPED("Editing keeps the still photo only. The motion part stays in the original."),
    TRANSPARENCY_FLATTENED("Transparent areas become white in the copy."),
    FIRST_FRAME_ONLY("Only the first frame is kept in the copy."),
    LOCATION_NOT_READABLE("Location could not be copied: the app is not allowed to read it."),
}

/** Pure decisions for saving a copy. The Android side ([Saver]) only carries them out. */
object SaveRules {
    const val OUTPUT_MIME = "image/jpeg"
    const val DEFAULT_QUALITY = 92

    /** Where a copy may go: the Images collection only accepts DCIM/ and Pictures/. */
    const val FALLBACK_FOLDER = "Pictures/Edited/"

    private val editSuffix = Regex("""_edit\d*$""", RegexOption.IGNORE_CASE)

    /**
     * `{name}_edit.jpg`, then `_edit2.jpg`, `_edit3.jpg` ... the first not in [taken] (case-insensitive).
     * Editing a copy again continues its number instead of stacking suffixes.
     */
    fun copyName(original: String, taken: Collection<String>): String {
        val used = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val dot = original.lastIndexOf('.')
        val stem = (if (dot > 0) original.substring(0, dot) else original).replace(editSuffix, "").ifEmpty { "photo" }
        var n = 1
        while (true) {
            val name = if (n == 1) "${stem}_edit.jpg" else "${stem}_edit$n.jpg"
            if (name.lowercase(Locale.ROOT) !in used) return name
            n++
        }
    }

    /** The original's folder when the Images collection allows it there, otherwise [FALLBACK_FOLDER]. */
    fun targetFolder(relativePath: String): String {
        val path = relativePath.trim().trimStart('/').let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }
        val top = path.substringBefore('/').lowercase(Locale.ROOT)
        return if (top == "dcim" || top == "pictures") path else FALLBACK_FOLDER
    }

    /** What to tell the user before or after saving [state] of a [sourceMime] file. */
    fun notes(sourceMime: String, features: MediaFeatures, state: EditState, hasAlpha: Boolean, canReadLocation: Boolean): List<SaveNote> {
        val mime = sourceMime.lowercase(Locale.ROOT)
        return buildList {
            if (mime != OUTPUT_MIME && mime != "image/jpg") add(SaveNote.SAVED_AS_JPEG)
            // The copy is written by our own encoder, which has no gain map: every edit drops it.
            if (features.ultraHdr && state.isEdited) add(SaveNote.HDR_DROPPED)
            if (features.motionPhoto && state.isEdited) add(SaveNote.MOTION_DROPPED)
            if (hasAlpha) add(SaveNote.TRANSPARENCY_FLATTENED)
            if (mime == "image/gif") add(SaveNote.FIRST_FRAME_ONLY)
            if (!canReadLocation) add(SaveNote.LOCATION_NOT_READABLE)
        }
    }
}

/**
 * Which EXIF tags the copy gets. Tag names are the EXIF names ExifInterface uses. Copied: capture time
 * and offsets, camera and lens, exposure, GPS (unless stripped), descriptive text. Rewritten:
 * Orientation (the pixels are already upright) and the pixel size. Not copied: the embedded thumbnail
 * (it would show the unedited picture) and maker notes.
 */
object ExifCarry {
    val COPIED = listOf(
        "DateTime", "DateTimeOriginal", "DateTimeDigitized", "SubSecTime", "SubSecTimeOriginal", "SubSecTimeDigitized",
        "OffsetTime", "OffsetTimeOriginal", "OffsetTimeDigitized",
        "Make", "Model", "LensMake", "LensModel", "BodySerialNumber",
        "ExposureTime", "FNumber", "ApertureValue", "ShutterSpeedValue", "BrightnessValue", "ExposureBiasValue",
        "ExposureProgram", "ExposureMode", "PhotographicSensitivity", "ISOSpeedRatings", "MeteringMode", "Flash",
        "FocalLength", "FocalLengthIn35mmFilm", "WhiteBalance", "LightSource", "SceneCaptureType", "DigitalZoomRatio",
        "Artist", "Copyright", "ImageDescription", "UserComment",
    )
    val GPS = listOf(
        "GPSVersionID", "GPSLatitude", "GPSLatitudeRef", "GPSLongitude", "GPSLongitudeRef", "GPSAltitude", "GPSAltitudeRef",
        "GPSTimeStamp", "GPSDateStamp", "GPSProcessingMethod", "GPSAreaInformation", "GPSSpeed", "GPSSpeedRef",
        "GPSImgDirection", "GPSImgDirectionRef", "GPSDestLatitude", "GPSDestLatitudeRef", "GPSDestLongitude", "GPSDestLongitudeRef",
    )

    private val exifDate = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
    private val exifOffset = DateTimeFormatter.ofPattern("xxx", Locale.ROOT)

    /**
     * The offset that makes wall-clock [dateTimeOriginal] mean [takenMs] (the library's instant for the
     * original), rounded to 15 minutes; when [takenMs] is unknown or more than 18 hours away, the offset
     * of [zone] at that wall time. Null if the date does not parse.
     */
    fun offsetFor(dateTimeOriginal: String, takenMs: Long, zone: ZoneId): String? {
        val wall = try {
            LocalDateTime.parse(dateTimeOriginal.trim().take(19), exifDate)
        } catch (_: DateTimeParseException) {
            return null
        }
        val diffMs = wall.toInstant(ZoneOffset.UTC).toEpochMilli() - takenMs
        val offset = if (takenMs > 0 && abs(diffMs) <= 18 * 3_600_000L) {
            ZoneOffset.ofTotalSeconds(((diffMs / 900_000.0).roundToLong() * 900).toInt())
        } else {
            zone.rules.getOffset(wall)
        }
        return exifOffset.format(wall.atOffset(offset))
    }

    /** Tags to read from the original. */
    val READ: List<String> get() = COPIED + GPS

    /**
     * The tags to write on the copy. [source] holds what the original had (missing tags absent). When the
     * original has no capture time, [takenMs] becomes DateTimeOriginal, so the copy sorts next to its original
     * after the media scanner reads it: pass only a date the user set or the camera recorded, 0 for an estimate
     * (`MediaItem.fileDateMs`). [offsetFromMs]: the camera's own instant for the original, which places an
     * original DateTimeOriginal that has no offset (`MediaItem.cameraDateMs`; 0 uses the zone).
     */
    fun plan(
        source: Map<String, String>,
        stripLocation: Boolean,
        takenMs: Long,
        zone: ZoneId,
        width: Int,
        height: Int,
        offsetFromMs: Long = takenMs,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (tag in COPIED) source[tag]?.takeIf { it.isNotBlank() }?.let { out[tag] = it }
        if (!stripLocation) for (tag in GPS) source[tag]?.takeIf { it.isNotBlank() }?.let { out[tag] = it }
        if ("DateTimeOriginal" !in out && takenMs > 0) {
            val t = Instant.ofEpochMilli(takenMs).atZone(zone)
            out["DateTimeOriginal"] = exifDate.format(t)
            out["OffsetTimeOriginal"] = exifOffset.format(t)
        }
        // Without an offset the media scanner only trusts DateTimeOriginal when the file's modified time is
        // within a day of it, which a fresh copy never is: it then clears DATE_TAKEN. So always write one.
        val dto = out["DateTimeOriginal"]
        if (dto != null && "OffsetTimeOriginal" !in out) offsetFor(dto, offsetFromMs, zone)?.let { out["OffsetTimeOriginal"] = it }
        out["Orientation"] = "1"
        out["PixelXDimension"] = width.toString()
        out["PixelYDimension"] = height.toString()
        out["ImageWidth"] = width.toString()
        out["ImageLength"] = height.toString()
        return out
    }
}

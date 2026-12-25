package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.domain.PhotoDetails
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** The viewer's copy (design 5.7 to 5.10), kept free of Android so it can be tested. */
internal object ViewerText {
    /** Top bar, first line: "24 Dec 2026", or "24 Dec" in the current year. */
    fun titleDate(ms: Long, source: DateSource, zone: ZoneId, locale: Locale, nowMs: Long): String {
        if (ms <= 0 || source == DateSource.UNKNOWN) return "Date unknown"
        val at = Instant.ofEpochMilli(ms).atZone(zone)
        val thisYear = Instant.ofEpochMilli(nowMs).atZone(zone).year == at.year
        return DateTimeFormatter.ofPattern(if (thisYear) "d MMM" else "d MMM yyyy", locale).format(at)
    }

    /** Top bar, second line: "18:42, Coorg", or just the time. Empty when the date is unknown. */
    fun titleTime(ms: Long, source: DateSource, zone: ZoneId, locale: Locale, is24Hour: Boolean, place: String? = null): String {
        if (ms <= 0 || source == DateSource.UNKNOWN) return place.orEmpty()
        val time = clock(Instant.ofEpochMilli(ms).atZone(zone), locale, is24Hour)
        return if (place.isNullOrBlank()) time else "$time, $place"
    }

    /** A top bar line in the Dot style: mono capitals, the place after a slash ("18:42 / COORG", DESIGN-DOT 5). */
    fun dotLine(text: String, locale: Locale = Locale.getDefault()): String = text.replaceFirst(", ", " / ").uppercase(locale)

    /** Info sheet date line: "Thursday, 24 December 2026". */
    fun longDate(ms: Long, zone: ZoneId, locale: Locale): String? {
        if (ms <= 0) return null
        return DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", locale).format(Instant.ofEpochMilli(ms).atZone(zone))
    }

    /** Info sheet date in dot type (DESIGN-DOT 5, viewer): "24 DEC 2026". The long date is its spoken form. */
    fun dotDate(ms: Long, zone: ZoneId, locale: Locale): String? {
        if (ms <= 0) return null
        return DateTimeFormatter.ofPattern("d MMM yyyy", locale).format(Instant.ofEpochMilli(ms).atZone(zone)).replace(".", "").uppercase(locale)
    }

    /** Info sheet time line in the Dot style, mono capitals with the weekday first: "THU / 18:42 / GMT+5:30". */
    fun dotTime(ms: Long, zone: ZoneId, locale: Locale, is24Hour: Boolean): String? {
        val time = timeAndZone(ms, zone, locale, is24Hour) ?: return null
        val day = DateTimeFormatter.ofPattern("EEE", locale).format(Instant.ofEpochMilli(ms).atZone(zone)).replace(".", "")
        return dotLine("$day, $time", locale).replace(", ", " / ")
    }

    /** Info sheet time line: "18:42, GMT+5:30". */
    fun timeAndZone(ms: Long, zone: ZoneId, locale: Locale, is24Hour: Boolean): String? {
        if (ms <= 0) return null
        val at = Instant.ofEpochMilli(ms).atZone(zone)
        return "${clock(at, locale, is24Hour)}, ${gmt(at)}"
    }

    /** "GMT+5:30", "GMT-8", "GMT". */
    fun gmt(at: ZonedDateTime): String {
        val total = at.offset.totalSeconds
        if (total == 0) return "GMT"
        val sign = if (total < 0) "-" else "+"
        val h = abs(total) / 3600
        val m = (abs(total) % 3600) / 60
        return if (m == 0) "GMT$sign$h" else "GMT$sign$h:%02d".format(Locale.US, m)
    }

    /** The honest fallback line under the date when the camera did not record it; null when it did. */
    fun dateFallback(source: DateSource): String? = when (source) {
        DateSource.TAKEN -> null
        DateSource.FILENAME -> "Date from file name"
        DateSource.MODIFIED -> "Date from last change"
        DateSource.ADDED -> "Date from when the file was added"
        DateSource.UNKNOWN -> "No date in this file"
        DateSource.SET -> "Date set in Photos"
        DateSource.SET_ESTIMATE -> "Estimated date, shifted in Photos"
    }

    /** "12.5 MP, 4080 x 3060, 3.4 MB, JPEG"; parts that are unknown are left out. */
    fun fileLine(width: Int, height: Int, sizeBytes: Long, mime: String, isVideo: Boolean): String {
        // "JPEG image" -> "JPEG"; a bare "Image" (unknown format) says nothing.
        val format = MediaFormat.type(mime, isVideo).takeIf { ' ' in it }?.substringBefore(' ')
        return listOfNotNull(
            if (!isVideo) MediaFormat.megapixels(width, height) else null,
            if (width > 0 && height > 0) "$width x $height" else null,
            if (sizeBytes > 0) MediaFormat.fileSize(sizeBytes) else null,
            format,
        ).joinToString(", ")
    }

    /** "f/1.8, 1/120 s, 24 mm, ISO 50" (the design's order), or null when the file has none of them. */
    fun cameraLine(d: PhotoDetails): String? =
        listOfNotNull(d.aperture, d.exposure, d.focalLength, d.iso).takeIf { it.isNotEmpty() }?.joinToString(", ")

    /** "12.4244, 75.7382". */
    fun coordinates(lat: Double, lon: Double): String = "%.4f, %.4f".format(Locale.US, lat, lon)

    /** "0:42, 30 fps" for the video row. */
    fun videoLine(durationText: String?, fps: Float?): String? =
        listOfNotNull(durationText, fps?.takeIf { it > 0f }?.let { "${trimFps(it)} fps" }).takeIf { it.isNotEmpty() }?.joinToString(", ")

    /** A video codec MIME type as people know it: "H.264", "HEVC", "AV1"... */
    fun codec(mime: String?): String? = when (mime?.lowercase(Locale.US)) {
        null, "" -> null
        "video/avc" -> "H.264"
        "video/hevc" -> "HEVC (H.265)"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/mp4v-es" -> "MPEG-4"
        "video/3gpp" -> "H.263"
        "video/dolby-vision" -> "Dolby Vision"
        else -> mime.substringAfter('/').uppercase(Locale.US)
    }

    /** Whole days until the system deletes a trashed item (rounded up), 0 when it is due. */
    fun daysLeftCount(expiresSec: Long, nowMs: Long): Int {
        val left = expiresSec * 1000 - nowMs
        return if (left <= 0) 0 else kotlin.math.ceil(left.toDouble() / 86_400_000L).toInt()
    }

    /** "12 days left" for an item in the trash. */
    fun daysLeft(expiresSec: Long, nowMs: Long): String = when (val days = daysLeftCount(expiresSec, nowMs)) {
        0 -> "Deletes soon"
        1 -> "1 day left"
        else -> "$days days left"
    }

    /** TalkBack label of the image: "Photo, 24 December 2026, 18:42". */
    fun imageDescription(isVideo: Boolean, ms: Long, source: DateSource, zone: ZoneId, locale: Locale, is24Hour: Boolean): String {
        val kind = if (isVideo) "Video" else "Photo"
        if (ms <= 0 || source == DateSource.UNKNOWN) return kind
        val at = Instant.ofEpochMilli(ms).atZone(zone)
        return "$kind, ${DateTimeFormatter.ofPattern("d MMMM yyyy", locale).format(at)}, ${clock(at, locale, is24Hour)}"
    }

    /** "Seek, 12 seconds of 42 seconds". */
    fun seekDescription(positionMs: Long, durationMs: Long): String = "Seek, ${seconds(positionMs)} of ${seconds(durationMs)}"

    private fun seconds(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s == 1L) "1 second" else "$s seconds"
    }

    /** "1x", "0.5x", "1.5x". */
    fun speed(value: Float): String = if (value == value.toInt().toFloat()) "${value.toInt()}x" else "${value}x"

    private fun clock(at: ZonedDateTime, locale: Locale, is24Hour: Boolean): String =
        DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a", locale).format(at)

    private fun trimFps(fps: Float): String {
        val r = kotlin.math.round(fps * 100f) / 100f
        return if (abs(r - kotlin.math.round(r)) < 0.01f) kotlin.math.round(r).toInt().toString() else "%.2f".format(Locale.US, r)
    }
}

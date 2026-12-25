package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Text the viewer shows for a photo: numbers from EXIF and MediaStore turned into short, readable labels. */
object MediaFormat {
    private const val DAY_MS = 86_400_000L

    /** "512 B", "2.4 MB", "980 KB", "1.2 GB". Decimal units, like Android's own Files app. */
    fun fileSize(bytes: Long): String {
        if (bytes < 1000) return "${bytes.coerceAtLeast(0)} B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes / 1000.0
        var unit = 0
        // 999.96 KB would print as "1000 KB": move up a unit before rounding does.
        while (unit < units.lastIndex && value >= 999.5) {
            value /= 1000.0
            unit++
        }
        val text = if (value < 9.95) "%.1f".format(Locale.US, value) else value.roundToLong().toString()
        return "$text ${units[unit]}"
    }

    /** "12.0 MP". */
    fun megapixels(width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        return "%.1f MP".format(Locale.US, width.toLong() * height / 1_000_000.0)
    }

    /** "4032 × 3024". */
    fun resolution(width: Int, height: Int): String? =
        if (width > 0 && height > 0) "$width × $height" else null

    /** "1/125 s" for short exposures, "2.5 s" for long ones. */
    fun exposure(seconds: Double): String? {
        if (seconds <= 0 || seconds.isNaN()) return null
        if (seconds >= 1) return "${trim(seconds, 1)} s"
        val denominator = (1 / seconds).roundToLong()
        // 0.4 s is not 1/3 s: only use a fraction when it is close to the real value.
        return if (denominator >= 2 && abs(1.0 / denominator - seconds) / seconds < 0.05) "1/$denominator s" else "${trim(seconds, 1)} s"
    }

    /** "f/1.8", "f/2", "f/16". */
    fun aperture(fNumber: Double): String? = if (fNumber > 0) "f/${trim(fNumber, 1)}" else null

    /** f-number from an APEX aperture value (when only that tag exists). */
    fun apertureFromApex(apex: Double): Double = 2.0.pow(apex / 2)

    /** "24 mm", "4.3 mm". */
    fun focalLength(mm: Double): String? = if (mm > 0) "${trim(mm, 1)} mm" else null

    fun iso(value: Int): String? = if (value > 0) "ISO $value" else null

    /** The EXIF Flash tag: bit 0 = fired, bit 5 = the camera has no flash (then nothing is shown). */
    fun flash(value: Int?): String? = when {
        value == null || value < 0 -> null
        value and 0x20 != 0 -> null
        value and 0x01 != 0 -> "Flash fired"
        else -> "No flash"
    }

    /** "Google Pixel 8", without repeating the maker when the model already starts with it ("Canon EOS R5"). */
    fun camera(make: String?, model: String?): String? {
        val mk = make?.trim().orEmpty()
        val md = model?.trim().orEmpty()
        return when {
            mk.isEmpty() && md.isEmpty() -> null
            md.isEmpty() -> mk
            mk.isEmpty() || md.startsWith(mk, ignoreCase = true) -> md
            else -> "$mk $md"
        }
    }

    /** "1/125 s" style numbers arrive as "1/125", "0.008" or "4500/1000"; null when unreadable. */
    fun number(raw: String?): Double? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val slash = s.indexOf('/')
        if (slash < 0) return s.toDoubleOrNull()?.takeIf { it.isFinite() }
        val num = s.substring(0, slash).trim().toDoubleOrNull() ?: return null
        val den = s.substring(slash + 1).trim().toDoubleOrNull() ?: return null
        return if (den == 0.0) null else num / den
    }

    /** An EXIF GPS coordinate ("37/1,25/1,1234/100" with ref "N"/"S"/"E"/"W") in signed degrees. */
    fun gpsDegrees(dms: String?, ref: String?): Double? {
        val parts = dms?.split(',')?.map { number(it) ?: return null } ?: return null
        if (parts.isEmpty() || parts.size > 3) return null
        val deg = parts[0] + (parts.getOrElse(1) { 0.0 } / 60) + (parts.getOrElse(2) { 0.0 } / 3600)
        val negative = ref?.trim()?.uppercase(Locale.US) in setOf("S", "W")
        return if (negative) -deg else deg
    }

    /** ISO 6709 location from video metadata, for example "+37.4219-122.0840/" or "+37.4219-122.0840+012.3/". */
    fun iso6709(raw: String?): Pair<Double, Double>? {
        val m = Regex("""^([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""").find(raw?.trim().orEmpty()) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        return if (validLocation(lat, lon)) lat to lon else null
    }

    /** 0,0 is what many apps write when there was no fix; out-of-range values are corrupt. */
    fun validLocation(lat: Double, lon: Double): Boolean =
        lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    /** "37.42199° N, 122.08405° W". */
    fun coordinates(lat: Double, lon: Double): String =
        "%.5f° %s, %.5f° %s".format(Locale.US, abs(lat), if (lat >= 0) "N" else "S", abs(lon), if (lon >= 0) "E" else "W")

    /** A geo: link maps apps understand, with a pin at the spot. */
    fun geoUri(lat: Double, lon: Double): String {
        val p = "%.6f,%.6f".format(Locale.US, lat, lon)
        return "geo:$p?q=$p"
    }

    /** "Deletes in 12 days" for an item in the trash; [expiresSec] is MediaStore's DATE_EXPIRES. */
    fun deletesIn(expiresSec: Long, nowMs: Long): String {
        val left = expiresSec * 1000 - nowMs
        if (left <= 0) return "Deletes soon"
        val days = ceil(left.toDouble() / DAY_MS).toInt()
        return if (days == 1) "Deletes in 1 day" else "Deletes in $days days"
    }

    /** Viewer title: "24 Dec 2026, 14:05", plus "estimated" when the date was not recorded by the camera. */
    fun title(ms: Long, source: DateSource, zone: ZoneId, locale: Locale, is24Hour: Boolean): String {
        if (ms <= 0 || source == DateSource.UNKNOWN) return "Date unknown"
        val text = DateTimeFormatter.ofPattern("d MMM yyyy, ${if (is24Hour) "HH:mm" else "h:mm a"}", locale)
            .format(Instant.ofEpochMilli(ms).atZone(zone))
        return if (source == DateSource.TAKEN || source == DateSource.SET) text else "$text · estimated"
    }

    /** Long form for the info sheet: "Thursday, 24 December 2026 · 14:05". */
    fun longDate(ms: Long, zone: ZoneId, locale: Locale, is24Hour: Boolean): String? {
        if (ms <= 0) return null
        return DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy · ${if (is24Hour) "HH:mm" else "h:mm a"}", locale)
            .format(Instant.ofEpochMilli(ms).atZone(zone))
    }

    /** Where the date came from, said plainly. */
    fun dateSource(source: DateSource): String = when (source) {
        DateSource.TAKEN -> "Taken by the camera"
        DateSource.FILENAME -> "Estimated from the file name"
        DateSource.MODIFIED -> "Estimated from when the file was last changed"
        DateSource.ADDED -> "Estimated from when the file was added"
        DateSource.UNKNOWN -> "No date recorded"
        DateSource.SET -> "Set in Photos"
        DateSource.SET_ESTIMATE -> "Estimated, then shifted in Photos"
    }

    /** "JPEG image", "MP4 video", from a MIME type. */
    fun type(mime: String, isVideo: Boolean): String {
        val sub = mime.substringAfter('/', "").substringBefore(';').lowercase(Locale.US)
        val name = when (sub) {
            "jpeg", "jpg" -> "JPEG"
            "heic", "heif" -> "HEIC"
            "quicktime" -> "MOV"
            "x-matroska" -> "MKV"
            "3gpp" -> "3GP"
            "" -> ""
            else -> sub.removePrefix("x-").uppercase(Locale.US)
        }
        val kind = if (isVideo) "video" else "image"
        return if (name.isEmpty()) kind.replaceFirstChar { it.titlecase(Locale.US) } else "$name $kind"
    }

    /** Up to [decimals] decimals, without a trailing ".0". */
    private fun trim(value: Double, decimals: Int): String {
        val factor = 10.0.pow(decimals)
        val rounded = (value * factor).roundToInt() / factor
        return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else "%.${decimals}f".format(Locale.US, rounded)
    }
}

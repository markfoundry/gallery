package com.markfoundry.gallery.domain

/**
 * What the camera recorded about a photo, already formatted. Every field is optional: missing data is
 * left out of the info sheet, never shown as a dash.
 */
data class PhotoDetails(
    val camera: String? = null,
    val lens: String? = null,
    val aperture: String? = null,
    val exposure: String? = null,
    val iso: String? = null,
    val focalLength: String? = null,
    val flash: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** True when the file is stored a quarter turn from how it is shown (EXIF orientation 5 to 8). */
    val quarterTurn: Boolean = false,
) {
    val hasCamera: Boolean get() = listOfNotNull(camera, lens, aperture, exposure, iso, focalLength, flash).isNotEmpty()
    val hasLocation: Boolean get() = latitude != null && longitude != null

    /** "f/1.8 · 1/125 s · ISO 100 · 24 mm", or null when none is known. */
    val settingsLine: String?
        get() = listOfNotNull(aperture, exposure, iso, focalLength).takeIf { it.isNotEmpty() }?.joinToString(" · ")

    companion object {
        // EXIF tag names (the same strings androidx ExifInterface uses), so this stays free of Android classes.
        const val MAKE = "Make"
        const val MODEL = "Model"
        const val LENS_MODEL = "LensModel"
        const val F_NUMBER = "FNumber"
        const val APERTURE_VALUE = "ApertureValue"
        const val EXPOSURE_TIME = "ExposureTime"
        const val ISO = "PhotographicSensitivity"
        const val FOCAL_LENGTH = "FocalLength"
        const val FLASH = "Flash"
        const val GPS_LATITUDE = "GPSLatitude"
        const val GPS_LATITUDE_REF = "GPSLatitudeRef"
        const val GPS_LONGITUDE = "GPSLongitude"
        const val GPS_LONGITUDE_REF = "GPSLongitudeRef"
        const val ORIENTATION = "Orientation"

        /** [tag] returns the raw EXIF string for a tag name, or null. */
        fun fromExif(tag: (String) -> String?): PhotoDetails {
            val fNumber = MediaFormat.number(tag(F_NUMBER))
                ?: MediaFormat.number(tag(APERTURE_VALUE))?.let(MediaFormat::apertureFromApex)
            // ISO can be a list ("100,0") in some files: the first value is the one that counts.
            val iso = tag(ISO)?.substringBefore(',')?.trim()?.toIntOrNull()
            val lat = MediaFormat.gpsDegrees(tag(GPS_LATITUDE), tag(GPS_LATITUDE_REF))
            val lon = MediaFormat.gpsDegrees(tag(GPS_LONGITUDE), tag(GPS_LONGITUDE_REF))
            val located = lat != null && lon != null && MediaFormat.validLocation(lat, lon)
            return PhotoDetails(
                camera = MediaFormat.camera(tag(MAKE), tag(MODEL)),
                lens = tag(LENS_MODEL)?.trim()?.takeIf { it.isNotEmpty() },
                aperture = fNumber?.let(MediaFormat::aperture),
                exposure = MediaFormat.number(tag(EXPOSURE_TIME))?.let(MediaFormat::exposure),
                iso = iso?.let(MediaFormat::iso),
                focalLength = MediaFormat.number(tag(FOCAL_LENGTH))?.let(MediaFormat::focalLength),
                flash = MediaFormat.flash(tag(FLASH)?.trim()?.toIntOrNull()),
                latitude = if (located) lat else null,
                longitude = if (located) lon else null,
                quarterTurn = tag(ORIENTATION)?.trim()?.toIntOrNull() in 5..8,
            )
        }
    }
}

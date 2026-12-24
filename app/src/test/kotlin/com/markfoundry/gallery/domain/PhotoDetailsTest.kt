package com.markfoundry.gallery.domain

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoDetailsTest {
    @Test
    fun tagNamesMatchExifInterface() {
        assertEquals(ExifInterface.TAG_MAKE, PhotoDetails.MAKE)
        assertEquals(ExifInterface.TAG_MODEL, PhotoDetails.MODEL)
        assertEquals(ExifInterface.TAG_LENS_MODEL, PhotoDetails.LENS_MODEL)
        assertEquals(ExifInterface.TAG_F_NUMBER, PhotoDetails.F_NUMBER)
        assertEquals(ExifInterface.TAG_APERTURE_VALUE, PhotoDetails.APERTURE_VALUE)
        assertEquals(ExifInterface.TAG_EXPOSURE_TIME, PhotoDetails.EXPOSURE_TIME)
        assertEquals(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, PhotoDetails.ISO)
        assertEquals(ExifInterface.TAG_FOCAL_LENGTH, PhotoDetails.FOCAL_LENGTH)
        assertEquals(ExifInterface.TAG_FLASH, PhotoDetails.FLASH)
        assertEquals(ExifInterface.TAG_GPS_LATITUDE, PhotoDetails.GPS_LATITUDE)
        assertEquals(ExifInterface.TAG_GPS_LATITUDE_REF, PhotoDetails.GPS_LATITUDE_REF)
        assertEquals(ExifInterface.TAG_GPS_LONGITUDE, PhotoDetails.GPS_LONGITUDE)
        assertEquals(ExifInterface.TAG_GPS_LONGITUDE_REF, PhotoDetails.GPS_LONGITUDE_REF)
        assertEquals(ExifInterface.TAG_ORIENTATION, PhotoDetails.ORIENTATION)
    }

    @Test
    fun quarterTurnFromOrientation() {
        // 6 and 8 are the usual portrait phone photos; 5 and 7 are mirrored quarter turns.
        for (o in listOf("5", "6", "7", "8")) assertTrue(PhotoDetails.fromExif { if (it == "Orientation") o else null }.quarterTurn)
        for (o in listOf("1", "2", "3", "4", "0", "x")) assertFalse(PhotoDetails.fromExif { if (it == "Orientation") o else null }.quarterTurn)
    }

    @Test
    fun fullCameraRecord() {
        // The strings ExifInterface.getAttribute returns for a typical phone photo.
        val tags = mapOf(
            "Make" to "Google", "Model" to "Pixel 8", "LensModel" to "Pixel 8 back camera 6.9mm f/1.68",
            "FNumber" to "1.68", "ExposureTime" to "0.008", "PhotographicSensitivity" to "100",
            "FocalLength" to "6900/1000", "Flash" to "16",
            "GPSLatitude" to "37/1,25/1,1920/100", "GPSLatitudeRef" to "N",
            "GPSLongitude" to "122/1,5/1,0/1", "GPSLongitudeRef" to "W",
        )
        val d = PhotoDetails.fromExif { tags[it] }
        assertEquals("Google Pixel 8", d.camera)
        assertEquals("Pixel 8 back camera 6.9mm f/1.68", d.lens)
        assertEquals("f/1.7", d.aperture)
        assertEquals("1/125 s", d.exposure)
        assertEquals("ISO 100", d.iso)
        assertEquals("6.9 mm", d.focalLength)
        assertEquals("No flash", d.flash)
        assertEquals("f/1.7 · 1/125 s · ISO 100 · 6.9 mm", d.settingsLine)
        assertTrue(d.hasCamera)
        assertTrue(d.hasLocation)
        assertEquals(-122.0833, d.longitude!!, 1e-3)
    }

    @Test
    fun missingDataIsLeftOut() {
        val d = PhotoDetails.fromExif { null }
        assertEquals(PhotoDetails(), d)
        assertFalse(d.hasCamera)
        assertFalse(d.hasLocation)
        assertNull(d.settingsLine)
    }

    @Test
    fun apertureFallsBackToApexValueAndIsoListTakesFirst() {
        val tags = mapOf("ApertureValue" to "2/1", "PhotographicSensitivity" to "200,0")
        val d = PhotoDetails.fromExif { tags[it] }
        assertEquals("f/2", d.aperture)
        assertEquals("ISO 200", d.iso)
        assertEquals("f/2 · ISO 200", d.settingsLine)
    }

    @Test
    fun zeroZeroGpsIsNoLocation() {
        val tags = mapOf(
            "GPSLatitude" to "0/1,0/1,0/1", "GPSLatitudeRef" to "N",
            "GPSLongitude" to "0/1,0/1,0/1", "GPSLongitudeRef" to "E",
        )
        assertFalse(PhotoDetails.fromExif { tags[it] }.hasLocation)
    }
}

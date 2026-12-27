package com.markfoundry.gallery.actions

import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Write to the file" for dates (owner request 12-25): the camera's own layout, changed in place and read back. */
class ExifDatePatchTest {
    private val zone = ZoneId.of("Asia/Kolkata")

    private fun tiff(little: Boolean, offsets: Boolean = true, dateCount: Int = 20): ByteArray =
        DateFixtures.tiff(little, if (offsets) DateFixtures.CAMERA else DateFixtures.CAMERA.filterKeys { !it.startsWith("Offset") }, dateCount)

    private fun jpeg(tiff: ByteArray) = MetadataFixtures.jpeg(exif = tiff, xmp = MetadataFixtures.XMP_PLAIN, tail = ByteArray(500) { 7 })

    private fun exifOf(bytes: ByteArray) = ExifInterface(ByteArrayInputStream(bytes))

    @Test
    fun theDatesAreWrittenInPlaceAndExifInterfaceReadsThemBack() {
        for (little in listOf(true, false)) {
            val before = jpeg(tiff(little))
            val ms = 1_766_000_000_000L
            val values = ExifDateTags.values(ms, zone)
            val patches = ExifDatePatch.plan(ArraySource(before), values)
            assertNotNull("little=$little", patches)
            assertEquals("the three dates and the three offsets", 6, patches!!.size)
            val after = before.copyOf().also { b -> patches.forEach { p -> p.bytes.copyInto(b, p.offset.toInt()) } }
            // Same length, same image data (and what follows it: the Motion Photo video, a gain map).
            assertEquals(before.size, after.size)
            assertEquals(JpegOrientation.pixelHash(ArraySource(before)), JpegOrientation.pixelHash(ArraySource(after)))
            val exif = exifOf(after)
            assertEquals(values[ExifDateTags.ORIGINAL], exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertEquals(values[ExifDateTags.DIGITIZED], exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED))
            assertEquals("IFD0's DateTime says the same date, not the old one", values[ExifDateTags.ORIGINAL], exif.getAttribute(ExifInterface.TAG_DATETIME))
            assertEquals("+05:30", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
            assertEquals("+05:30", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED))
            assertEquals("+05:30", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME))
            assertEquals("Pixel", exif.getAttribute(ExifInterface.TAG_MAKE))
            // Read back by the pure reader too, and the instant is exactly the one asked for (whole seconds).
            val read = ExifDatePatch.read(ArraySource(after))
            assertTrue(ExifDateTags.holds(read, values))
            assertEquals(ms / 1000 * 1000, ExifDateTags.instant(read))
        }
    }

    @Test
    fun undoWritesTheOldValuesBackByteForByte() {
        val before = jpeg(tiff(little = false))
        val old = ExifDatePatch.read(ArraySource(before))
        assertEquals("2019:07:14 18:42:05", old[ExifDateTags.ORIGINAL])
        assertEquals("+01:00", old[ExifDateTags.OFFSET_ORIGINAL])
        val changed = before.copyOf().also { b -> ExifDatePatch.plan(ArraySource(before), ExifDateTags.values(1_700_000_000_000L, zone))!!.forEach { it.bytes.copyInto(b, it.offset.toInt()) } }
        val back = changed.copyOf().also { b -> ExifDatePatch.plan(ArraySource(changed), old)!!.forEach { it.bytes.copyInto(b, it.offset.toInt()) } }
        assertTrue(before.contentEquals(back))
    }

    @Test
    fun aFileWithoutOffsetsOrWithOtherLengthsIsLeftToTheRewrite() {
        val values = ExifDateTags.values(1_766_000_000_000L, zone)
        assertNull(ExifDatePatch.plan(ArraySource(jpeg(tiff(little = true, offsets = false))), values))
        assertNull(ExifDatePatch.plan(ArraySource(jpeg(tiff(little = true, dateCount = 24))), values))
        assertNull(ExifDatePatch.plan(ArraySource(MetadataFixtures.jpeg(exif = null)), values))
        assertNull(ExifDatePatch.plan(ArraySource(MetadataFixtures.png()), values))
        // Only the dates when that is all that is asked (the offsets are not there to write).
        val datesOnly = values.filterKeys { it == ExifDateTags.ORIGINAL || it == ExifDateTags.DIGITIZED }
        assertEquals(2, ExifDatePatch.plan(ArraySource(jpeg(tiff(little = true, offsets = false))), datesOnly)!!.size)
    }

    @Test
    fun theOffsetIsTheZonesAtThatInstantAndTheValuesHaveTheExifLengths() {
        val paris = ZoneId.of("Europe/Paris")
        val summer = ExifDateTags.values(1_752_000_000_000L, paris)
        val winter = ExifDateTags.values(1_766_000_000_000L, paris)
        assertEquals("+02:00", summer[ExifDateTags.OFFSET_ORIGINAL])
        assertEquals("+01:00", winter[ExifDateTags.OFFSET_ORIGINAL])
        assertEquals(19, winter.getValue(ExifDateTags.ORIGINAL).length)
        assertEquals(6, winter.getValue(ExifDateTags.OFFSET_DIGITIZED).length)
        assertEquals("+00:00", ExifDateTags.values(0, ZoneId.of("UTC"))[ExifDateTags.OFFSET_ORIGINAL])
        assertEquals(1_766_000_000_000L, ExifDateTags.instant(winter))
        assertNull(ExifDateTags.instant(mapOf(ExifDateTags.ORIGINAL to "2019:07:14 18:42:05")))
    }

    @Test
    fun aSetDateMovesEveryDateTagTheFileHoldsAndAddsOnlyWhatAndroidNeeds() {
        val ms = 1_766_000_000_000L
        val all = ExifDateTags.values(ms, zone)
        assertEquals("a camera's file: all six", all, ExifDateTags.forFile(ms, zone, DateFixtures.CAMERA))
        // A file without DateTime, CreateDate's offset and DateTime's offset (some cameras leave them out): none of them is added.
        val some = DateFixtures.CAMERA.filterKeys { it != ExifDateTags.DATE_TIME && it != ExifDateTags.OFFSET_DIGITIZED && it != ExifDateTags.OFFSET }
        assertEquals(setOf(ExifDateTags.ORIGINAL, ExifDateTags.DIGITIZED, ExifDateTags.OFFSET_ORIGINAL), ExifDateTags.forFile(ms, zone, some).keys)
        // A file with no date at all gets the date and its offset, which Android's scanner and this app read.
        assertEquals(setOf(ExifDateTags.ORIGINAL, ExifDateTags.OFFSET_ORIGINAL), ExifDateTags.forFile(ms, zone, emptyMap()).keys)
        assertTrue(ExifDateTags.forFile(ms, zone, some).all { (tag, value) -> all[tag] == value })
        // Such a file is still changed in place: only the slots it has are written.
        val patches = ExifDatePatch.plan(ArraySource(jpeg(DateFixtures.tiff(little = true, tags = some))), ExifDateTags.forFile(ms, zone, some))
        assertEquals(3, patches?.size)
    }

    @Test
    fun aNewDateIsWrittenInTheFilesOwnOffsetWhenItHasOne() {
        val phone = ZoneId.of("Asia/Kolkata")
        assertEquals(ZoneOffset.of("+01:00"), ExifDateTags.zoneOf(DateFixtures.CAMERA, phone))
        assertEquals(phone, ExifDateTags.zoneOf(mapOf(ExifDateTags.OFFSET_ORIGINAL to "   :  "), phone))
        assertEquals(phone, ExifDateTags.zoneOf(emptyMap(), phone))
    }
}

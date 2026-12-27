package com.markfoundry.gallery.actions

import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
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

    /** A big-endian TIFF block: IFD0 with Make, then IFD1 (a thumbnail's) with [ifd1] entries (tag, type, count, 4 value bytes inline). */
    private fun tiffWithIfd1(vararg ifd1: Triple<Int, Int, Long>): ByteArray {
        val o = MetadataFixtures.Out().ascii("MM").u16(42).u32(8)
        val ifd1At = 8L + 2 + 12 + 4
        o.u16(1).u16(0x010F).u16(2).u32(4).ascii("Pix\u0000").u32(ifd1At)
        o.u16(ifd1.size)
        for ((tag, type, count) in ifd1) o.u16(tag).u16(type).u32(count).u32(0)
        return o.u32(0).toByteArray()
    }

    /** The same with IFD0 holding only the Exif IFD pointer, and the Exif IFD holding [exif] entries. */
    private fun tiffWithExifIfd(vararg exif: Triple<Int, Int, Long>): ByteArray {
        val o = MetadataFixtures.Out().ascii("MM").u16(42).u32(8)
        val exifAt = 8L + 2 + 12 + 4
        o.u16(1).u16(0x8769).u16(4).u32(1).u32(exifAt).u32(0)
        o.u16(exif.size)
        for ((tag, type, count) in exif) o.u16(tag).u16(type).u32(count).u32(0)
        return o.u32(0).toByteArray()
    }

    @Test
    fun aDateTimeEntryIsFoundWhereverExifInterfaceReadsOne() {
        assertEquals(true, ExifDatePatch.hasDateTime(ArraySource(jpeg(tiff(little = true)))))
        assertEquals(true, ExifDatePatch.hasDateTime(ArraySource(jpeg(tiff(little = false)))))
        val noDateTime = DateFixtures.CAMERA.filterKeys { it != ExifDateTags.DATE_TIME }
        assertEquals(false, ExifDatePatch.hasDateTime(ArraySource(DateFixtures.jpeg(noDateTime, little = true))))
        assertEquals(false, ExifDatePatch.hasDateTime(ArraySource(DateFixtures.jpeg(emptyMap()))))
        // Only in the thumbnail's IFD1, and of any type: it is there, and ExifInterface reports it.
        assertEquals(true, ExifDatePatch.hasDateTime(ArraySource(jpeg(tiffWithIfd1(Triple(0x0132, 3, 1L))))))
        assertEquals(false, ExifDatePatch.hasDateTime(ArraySource(jpeg(tiffWithIfd1(Triple(0x0100, 3, 1L))))))
        // Out of place in the Exif IFD: still there (a rewrite must not remove it as made up).
        assertEquals(true, ExifDatePatch.hasDateTime(ArraySource(jpeg(tiffWithExifIfd(Triple(0x0132, 2, 4L))))))
        assertEquals(false, ExifDatePatch.hasDateTime(ArraySource(jpeg(tiffWithExifIfd(Triple(0x9003, 2, 4L))))))
        // No EXIF block this can read: it cannot say.
        assertNull(ExifDatePatch.hasDateTime(ArraySource(MetadataFixtures.jpeg(exif = null))))
        assertNull(ExifDatePatch.hasDateTime(ArraySource(MetadataFixtures.png())))
    }

    /** What the phone's rewrite of the date tags does ([OriginalWrites], DatePort.rewriteTags), with the real ExifInterface. */
    private fun rewrite(file: File, tags: Map<String, String?>) = ExifInterface(file).apply {
        for ((tag, value) in tags) setAttribute(tag, value)
        saveAttributes()
    }

    @Test
    fun exifInterfaceMakesUpADateTimeFromDateTimeOriginalAndItsRewriteWritesItInUnlessItIsNamed() {
        // A file as a first DateTimeOriginal leaves it: the date and its offset, no DateTime. (Setting a value cannot run on the JVM, removing can.)
        val noDateTime = DateFixtures.CAMERA.filterKeys { it != ExifDateTags.DATE_TIME }
        val bytes = DateFixtures.jpeg(noDateTime)
        assertEquals(false, ExifDatePatch.hasDateTime(ArraySource(bytes)))
        assertEquals("the reader reports DateTimeOriginal as DateTime", noDateTime[ExifDateTags.ORIGINAL], exifOf(bytes).getAttribute(ExifInterface.TAG_DATETIME))
        val file = Files.createTempFile("dates", ".jpg").toFile()
        try {
            // An Undo that removes only the two tags it added: the rewrite writes the made-up DateTime into the file, with the date undone.
            file.writeBytes(bytes)
            rewrite(file, mapOf(ExifDateTags.ORIGINAL to null, ExifDateTags.OFFSET_ORIGINAL to null))
            assertEquals(true, FileSource(file).use { ExifDatePatch.hasDateTime(it) })
            assertEquals(noDateTime[ExifDateTags.ORIGINAL], FileSource(file).use { ExifDatePatch.read(it) }[ExifDateTags.DATE_TIME])
            // Naming DateTime as well keeps it out.
            file.writeBytes(bytes)
            rewrite(file, mapOf(ExifDateTags.ORIGINAL to null, ExifDateTags.OFFSET_ORIGINAL to null, ExifDateTags.DATE_TIME to null))
            assertEquals(false, FileSource(file).use { ExifDatePatch.hasDateTime(it) })
            val left = FileSource(file).use { ExifDatePatch.read(it) }
            assertNull(left[ExifDateTags.DATE_TIME])
            assertNull(left[ExifDateTags.ORIGINAL])
            assertNull(ExifInterface(file).getAttribute(ExifInterface.TAG_DATETIME))
        } finally {
            file.delete()
        }
    }

    @Test
    fun aNewDateIsWrittenInTheFilesOwnOffsetWhenItHasOne() {
        val phone = ZoneId.of("Asia/Kolkata")
        assertEquals(ZoneOffset.of("+01:00"), ExifDateTags.zoneOf(DateFixtures.CAMERA, phone))
        assertEquals(phone, ExifDateTags.zoneOf(mapOf(ExifDateTags.OFFSET_ORIGINAL to "   :  "), phone))
        assertEquals(phone, ExifDateTags.zoneOf(emptyMap(), phone))
    }
}

package com.markfoundry.gallery.actions

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P1 #7: the viewer's lossless rotate changes exactly the Orientation value and is verified before it is written. */
class JpegOrientationTest {
    @Test
    fun quarterTurnsFollowExifInterfacesOrder() {
        assertEquals(6, JpegOrientation.rotated(1, 90))
        assertEquals(3, JpegOrientation.rotated(6, 90))
        assertEquals(8, JpegOrientation.rotated(1, -90))
        assertEquals(1, JpegOrientation.rotated(8, 90))
        assertEquals(1, JpegOrientation.rotated(1, 360))
        // Flipped photos stay flipped.
        assertEquals(7, JpegOrientation.rotated(2, 90))
        assertEquals(5, JpegOrientation.rotated(2, -90))
        // Undefined (0) or out of range counts as upright.
        assertEquals(6, JpegOrientation.rotated(0, 90))
        assertEquals(6, JpegOrientation.rotated(42, 90))
        // Four turns either way come back.
        for (start in 1..8) {
            var v = start
            repeat(4) { v = JpegOrientation.rotated(v, 90) }
            assertEquals(start, v)
        }
    }

    @Test
    fun theRotatePatchIsTwoBytesInIfd0AndNothingElseChanges() {
        for (little in listOf(false, true)) {
            val before = MetadataFixtures.jpeg(exif = MetadataFixtures.tiff(little, orientation = 1))
            val plan = assertNotNullPlan(before, 90)
            assertEquals(1, plan.from)
            assertEquals(6, plan.to)
            assertArrayEquals(JpegOrientation.encode(1, little), before.copyOfRange(plan.offset.toInt(), plan.offset.toInt() + 2))
            val after = before.copyOf().also { plan.bytes.copyInto(it, plan.offset.toInt()) }
            assertEquals(6, JpegOrientation.find(ArraySource(after))?.value)
            assertTrue(JpegOrientation.differsOnlyAt(ArraySource(before), ArraySource(after), plan.offset, 2))
            // The image data, and with it the hash the write is checked against, is unchanged.
            assertEquals(JpegOrientation.pixelHash(ArraySource(before)), JpegOrientation.pixelHash(ArraySource(after)))
            // The location in the original is kept: rotating is not stripping.
            assertTrue(LocationStrip.plan(ArraySource(after)) is StripPlan.Strip)
        }
    }

    @Test
    fun aMotionPhotosVideoIsCoveredByThePixelHashAndKeptByTheRotate() {
        val before = MetadataFixtures.motionPhoto()
        val plan = assertNotNullPlan(before, -90)
        val after = before.copyOf().also { plan.bytes.copyInto(it, plan.offset.toInt()) }
        assertEquals(JpegOrientation.pixelHash(ArraySource(before)), JpegOrientation.pixelHash(ArraySource(after)))
        val damaged = after.copyOf().also { it[it.size - 20] = (it[it.size - 20] + 1).toByte() }
        assertFalse(JpegOrientation.pixelHash(ArraySource(before)) == JpegOrientation.pixelHash(ArraySource(damaged)))
    }

    @Test
    fun anyOtherDifferenceFailsTheCheck() {
        val a = MetadataFixtures.jpeg()
        val plan = assertNotNullPlan(a, 90)
        val b = a.copyOf().also { plan.bytes.copyInto(it, plan.offset.toInt()); it[it.size - 3] = 0x11 }
        assertFalse(JpegOrientation.differsOnlyAt(ArraySource(a), ArraySource(b), plan.offset, 2))
        assertFalse(JpegOrientation.differsOnlyAt(ArraySource(a), ArraySource(a.copyOf(a.size - 1)), plan.offset, 2))
        // Small read blocks give the same answer as one big one.
        assertTrue(JpegOrientation.differsOnlyAt(ArraySource(a), ArraySource(a.copyOf().also { plan.bytes.copyInto(it, plan.offset.toInt()) }), plan.offset, 2, block = 7))
    }

    @Test
    fun withoutAnInlineOrientationTheRotateIsACopy() {
        // No EXIF at all, or EXIF without the tag: there are no two bytes to change in place.
        assertNull(JpegOrientation.plan(ArraySource(MetadataFixtures.jpeg(exif = null)), 90))
        assertNull(JpegOrientation.plan(ArraySource("not a jpeg".toByteArray()), 90))
        assertNull(JpegOrientation.plan(ArraySource(MetadataFixtures.png()), 90))
    }

    private fun assertNotNullPlan(bytes: ByteArray, degrees: Int): JpegOrientation.Patch {
        val plan = JpegOrientation.plan(ArraySource(bytes), degrees)
        assertNotNull(plan)
        return plan!!
    }

    // The three answers of the TIFF reader: no Orientation tag, a readable one, a tag it cannot read (never taken for "none").

    private fun tiffRead(damage: (ByteArray) -> Unit = {}, limitShrink: Int = 0): JpegOrientation.TiffOrientation {
        val t = MetadataFixtures.tiff(little = false, orientation = 6, gps = false)
        damage(t)
        return JpegOrientation.readTiff(ArraySource(t), 0, t.size.toLong() - limitShrink)
    }

    @Test
    fun aTiffBlockWithItsOrientationIsRead() {
        val r = tiffRead() as JpegOrientation.TiffOrientation.Read
        assertEquals(6, r.found.value)
    }

    @Test
    fun aTiffBlockWithoutAnOrientationTagIsAbsent() {
        assertEquals(JpegOrientation.TiffOrientation.Absent, tiffRead({ t -> t[22] = 0x01; t[23] = 0x31 }))
    }

    @Test
    fun aTagOrBlockThatCannotBeReadIsUnreadableNotAbsent() {
        val faults = mapOf<String, (ByteArray) -> Unit>(
            "LONG type" to { t -> t[24] = 0; t[25] = 4 },
            "count 2" to { t -> t[29] = 2 },
            "IFD past the end" to { t -> t[4] = 0x10 },
            "byte order" to { t -> t[0] = 'X'.code.toByte() },
            "magic" to { t -> t[3] = 43 },
        )
        for ((name, damage) in faults) assertEquals(name, JpegOrientation.TiffOrientation.Unreadable, tiffRead(damage))
        // The Orientation entry itself lies beyond the end the caller allows.
        assertEquals(JpegOrientation.TiffOrientation.Unreadable, tiffRead(limitShrink = 30))
        assertNull(JpegOrientation.inTiff(ArraySource(ByteArray(4)), 0, 4))
    }
}

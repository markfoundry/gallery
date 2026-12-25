package com.markfoundry.gallery.actions

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A HEIC written by a real encoder (macOS ImageIO, from a synthetic 640 x 400 picture; no photo of anyone), not by the
 * test builder: its box layout is what the reader has to cope with in the wild.
 */
class RealHeifFileTest {
    private val bytes: ByteArray = javaClass.classLoader!!.getResourceAsStream("heif/apple-640x400.heic")!!.readBytes()

    @Test
    fun theLayoutOfARealFileIsRead() {
        val h = HeifLayout.read(ArraySource(bytes))
        assertEquals(1L, h.primary)
        assertEquals("hvc1", h.items.getValue(1).type)
        assertTrue(h.props.any { it.type == "irot" })
        assertTrue(h.props.any { it.type == "hvcC" })
        assertEquals(0, HeifRotate.angleOf(h, 1))
    }

    @Test
    fun itsOwnIrotIsPatchedInPlaceAndNothingElseChanges() {
        val p = HeifRotate.plan(ArraySource(bytes), 90) as HeifRotate.Plan.InPlace
        assertEquals(1, p.patches.size)
        val out = bytes.copyOf().also { p.patches.forEach { patch -> patch.bytes.copyInto(it, patch.offset.toInt()) } }
        assertNull(HeifRotate.verify(ArraySource(bytes), ArraySource(out), p))
        assertEquals(3, HeifRotate.angleOf(HeifLayout.read(ArraySource(out)), 1))
        assertEquals(1, bytes.indices.count { bytes[it] != out[it] })
    }

    @Test
    fun aFileWithTheIrotRemovedGetsOneAddedInARebuiltMeta() {
        // The irot property is made a harmless unknown one (its type changed in place), as if the writer had not made one.
        val h = HeifLayout.read(ArraySource(bytes))
        val irot = h.props.first { it.type == "irot" }.box
        val stripped = bytes.copyOf()
        "junk".toByteArray().copyInto(stripped, (h.metaStart + irot.start + 4).toInt())
        val p = HeifRotate.plan(ArraySource(stripped), -90)
        assertTrue(p is HeifRotate.Plan.Copy)
        p as HeifRotate.Plan.Copy
        val out = ByteArrayOutputStream().also { p.write(ArraySource(stripped), it) }.toByteArray()
        assertNull(HeifRotate.verify(ArraySource(stripped), ArraySource(out), p))
        assertEquals(1, HeifRotate.angleOf(HeifLayout.read(ArraySource(out)), 1))
        // The 9-byte irot box and one 1-byte association.
        assertEquals(stripped.size + 10, out.size)
    }
}

package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ArraySource
import com.markfoundry.gallery.convert.SamsungTrailer.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungTrailerTest {
    @Test
    fun namesAreReadFromTheDirectoryAtTheEnd() {
        val trailer = Jpeg.samsungTrailer(listOf("Image_UTC_Data", "DualShot_Meta_Info", "DualShot_DepthMap_1"))
        val bytes = Jpeg.camera(trailer = trailer)
        val t = SamsungTrailer.read(ArraySource(bytes))!!
        assertEquals(listOf("Image_UTC_Data", "DualShot_Meta_Info", "DualShot_DepthMap_1"), t.names)
        assertEquals((bytes.size - trailer.size).toLong(), t.start)
        assertTrue(t.readable)
    }

    @Test
    fun noTrailerIsNull() {
        assertNull(SamsungTrailer.read(ArraySource(Jpeg.camera())))
        assertNull(SamsungTrailer.read(ArraySource(ByteArray(3))))
    }

    @Test
    fun aDirectoryThatPointsOutsideTheFileIsUnreadableNotACrash() {
        val trailer = Jpeg.samsungTrailer(listOf("Image_UTC_Data"))
        // Make the directory length huge.
        val broken = trailer.copyOf().also { it[it.size - 8] = 0x7F; it[it.size - 5] = 0x7F }
        val t = SamsungTrailer.read(ArraySource(Jpeg.camera(trailer = broken)))!!
        assertTrue(!t.readable)
        assertEquals(Kind.OTHER, SamsungTrailer.kindOf(t))
    }

    @Test
    fun kindsByName() {
        assertEquals(Kind.MOTION, SamsungTrailer.kind("MotionPhoto_Data"))
        assertEquals(Kind.MOTION, SamsungTrailer.kind("MotionPhoto_Version"))
        assertEquals(Kind.PORTRAIT, SamsungTrailer.kind("DualShot_Meta_Info"))
        assertEquals(Kind.PORTRAIT, SamsungTrailer.kind("Dual_Shot_Info"))
        assertEquals(Kind.PORTRAIT, SamsungTrailer.kind("DepthMap_Info"))
        assertEquals(Kind.EDIT_HISTORY, SamsungTrailer.kind("PhotoEditor_Re_Edit_Data"))
        assertEquals(Kind.METADATA, SamsungTrailer.kind("Image_UTC_Data"))
        assertEquals(Kind.METADATA, SamsungTrailer.kind("Color_Display_P3"))
        assertEquals(Kind.OTHER, SamsungTrailer.kind("Interactive_Panorama_Info"))
    }

    @Test
    fun theWholeTrailerTakesItsMostImportantKind() {
        fun of(vararg names: String) = SamsungTrailer.kindOf(SamsungTrailer.Trailer(0, names.toList(), readable = true))
        assertEquals(Kind.METADATA, of("Image_UTC_Data", "MCC_Data"))
        assertEquals(Kind.PORTRAIT, of("Image_UTC_Data", "DualShot_DepthMap_1"))
        assertEquals(Kind.MOTION, of("DualShot_Meta_Info", "MotionPhoto_Data"))
        assertEquals(Kind.OTHER, of("Image_UTC_Data", "Something_New"))
        assertEquals(Kind.EDIT_HISTORY, of("PhotoEditor_Re_Edit_Data", "DualShot_Meta_Info"))
    }
}

package com.markfoundry.gallery.edit

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The decoders need a phone, so this reads the source: every decode the editor makes asks for sRGB pixels. */
class EditSourceColourTest {
    private val code = SourceScan.code(File(SourceScan.main, "edit/EditSource.kt"))

    private fun count(text: String) = code.windowed(text.length) { if (it == text) 1 else 0 }.sum()

    @Test
    fun everyDecodeOfTheEditorAsksForSrgb() {
        // A wide-gamut photo's numbers written to a file with no profile would be read as sRGB: duller or shifted colours.
        val regions = count(".decodeRegion(")
        val whole = count("ImageDecoder.decodeBitmap(")
        assertEquals(2, regions)
        assertEquals(2, whole)
        assertEquals(regions, count("inPreferredColorSpace = SRGB"))
        assertEquals(whole, count("d.setTargetColorSpace(SRGB)"))
        assertEquals(1, count("private val SRGB = ColorSpace.get(ColorSpace.Named.SRGB)"))
    }
}

package com.markfoundry.gallery.convert

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build

/**
 * The picture decoders of the single-photo tools. The decoder is the truth about an Ultra HDR gain map: a file whose XMP the
 * detector did not recognise still decodes with its gain map attached, and a HEIC or a smaller JPEG made from it keeps the
 * base picture only. Reading `hasGainmap()` here, before the map is let go of, is what lets the sheets say so.
 */
internal object SingleDecode {
    /** [gainmap]: the decoder found an Ultra HDR gain map on the picture (it is let go of here: nothing written carries it). */
    class Decoded(val bitmap: Bitmap, val gainmap: Boolean)

    /** Software pixels in sRGB at the file's size; a Display P3 JPG is converted, its out-of-gamut colours clipped. */
    fun srgb(source: ImageDecoder.Source): Decoded = decode(source) { d, _, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }

    /** Runs [config] on the decoder; returns the picture and whether it had a gain map, which is dropped from it. */
    fun decode(source: ImageDecoder.Source, config: ImageDecoder.OnHeaderDecodedListener): Decoded {
        val bitmap = ImageDecoder.decodeBitmap(source, config)
        var found = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap()) {
            found = true
            bitmap.gainmap = null
        }
        return Decoded(bitmap, found)
    }
}

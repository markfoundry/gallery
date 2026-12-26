package com.markfoundry.gallery.convert

import android.graphics.Bitmap
import android.graphics.ImageDecoder

/**
 * The decoder of "Compress..." (Convert uses the bulk tool's own, [PreparePlan.frame]). The decoder is the truth about an Ultra HDR
 * gain map: a file whose XMP the detector did not recognise still decodes with its gain map attached, and a smaller file made
 * from it keeps the base picture only. Reading it here ([HeicDecode.hasGainmap]), before the map is let go of, is what lets the
 * sheet and the run say so.
 */
internal object SingleDecode {
    /** [gainmap]: the decoder found an Ultra HDR gain map on the picture (it is let go of here: nothing written carries it). */
    class Decoded(val bitmap: Bitmap, val gainmap: Boolean)

    /** Runs [config] on the decoder; returns the picture and whether it had a gain map, which is dropped from it. */
    fun decode(source: ImageDecoder.Source, config: ImageDecoder.OnHeaderDecodedListener): Decoded {
        val bitmap = try {
            ImageDecoder.decodeBitmap(source, config)
        } catch (e: ImageDecoder.DecodeException) {
            // A truncated or damaged file: the one failure that says the photo itself is bad ([guardedMeasure]).
            throw UnreadablePhotoException(e)
        }
        val found = HeicDecode.hasGainmap(bitmap)
        if (found) HeicDecode.dropGainmap(bitmap)
        return Decoded(bitmap, found)
    }
}

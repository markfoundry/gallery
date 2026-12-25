package com.markfoundry.gallery.convert

/**
 * The decisions [PhotoConverter.prepare] makes between reading a JPG and handing its pixels to the encoder, with no
 * Android in them so they are tested on the JVM (PreparePlanTest): which bytes after the picture are explained, what
 * the decoder's gain map means, how an odd size is trimmed and what the EXIF block says about the result.
 */
object PreparePlan {
    /**
     * Run time, with the whole file read: the bytes after the primary image must be a readable Samsung trailer or lie
     * inside pictures the user allowed the HEIC to drop ([MpfImages]: large thumbnails always, the gain map with
     * [Allow.ultraHdr], any other with [Allow.extraImages]). The reason the JPG stays, or null.
     */
    fun afterFile(fileSize: Long, imageEnd: Long?, trailer: SamsungTrailer.Trailer?, info: JpegStructure.Info, ultraHdr: Boolean, allow: Allow): SkipReason? {
        val covered = MpfImages.ranges(MpfImages.classify(info, ultraHdr), allowGainMap = allow.ultraHdr, allowExtra = allow.extraImages)
        return SkipRules.trailing(fileSize, imageEnd, trailer, covered)
    }

    sealed interface Frame {
        /**
         * Encode the top-left [width] x [height] pixels of the decoded picture with [exif] (patched for the result, or
         * null when the file had none). [dropGainmap]: the decoder attached a gain map the HEIC cannot keep.
         */
        class Go(val width: Int, val height: Int, val exif: ByteArray?, val dropGainmap: Boolean) : Frame

        data class Kept(val reason: SkipReason) : Frame
    }

    /**
     * After the decode: [hasGainmap] is what the decoder says (the ground truth, whatever the file's XMP claimed), so a
     * photo with a gain map converts only when [Allow.ultraHdr] is on. An odd size is trimmed to its even region only
     * when [Allow.trimOdd] is on (one pixel row or column at most), and the EXIF block then gets the new pixel size.
     */
    fun frame(decodedWidth: Int, decodedHeight: Int, hasGainmap: Boolean, allow: Allow, exif: ByteArray?): Frame {
        if (hasGainmap && !allow.ultraHdr) return Frame.Kept(SkipReason.ULTRA_HDR)
        val odd = OddSize.isOdd(decodedWidth, decodedHeight)
        val (w, h) = (if (odd && !allow.trimOdd) null else OddSize.frame(decodedWidth, decodedHeight)) ?: return Frame.Kept(SkipReason.ODD_SIZE)
        val upright = exif?.let { ExifBlock.forUpright(it, w, h, resized = odd) ?: return Frame.Kept(SkipReason.DAMAGED_DETAILS) }
        return Frame.Go(w, h, upright, dropGainmap = hasGainmap)
    }
}

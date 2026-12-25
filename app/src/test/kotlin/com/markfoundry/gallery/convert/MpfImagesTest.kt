package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ArraySource
import com.markfoundry.gallery.edit.MediaFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one rule for the pictures an MPF index lists after the primary (bulk screen and single photo): which are a thumbnail, the gain map, or extra. */
class MpfImagesTest {
    private val thumb = JpegStructure.MPF_THUMBNAIL_1
    private val undefined = 0
    private val disparity = 0x020002

    private fun info(bytes: ByteArray) = JpegStructure.read(ArraySource(bytes))!!

    private fun gainXmp(length: Long?) = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0">
        <Container:Directory><rdf:Seq>
        <rdf:li><Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg"/></rdf:li>
        <rdf:li><Container:Item Item:Semantic="GainMap" Item:Mime="image/jpeg"${length?.let { " Item:Length=\"$it\"" }.orEmpty()}/></rdf:li>
        </rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>"""

    @Test
    fun theIndexGivesEachPicturesTypeSizeAndRealPosition() {
        val bytes = Jpeg.withPictures(listOf(thumb to 20_000, undefined to 300_000))
        val i = info(bytes)
        val primaryEnd = JpegStructure.imageEnd(ArraySource(bytes), i)!!
        assertEquals(listOf(thumb, undefined), i.mpfEntries.map { it.type })
        assertEquals(listOf(20_000L, 300_000L), i.mpfSecondarySizes)
        // The offsets count from the MPF header; the parsed start is the file offset the picture is really at.
        assertEquals(primaryEnd, i.mpfEntries[0].start)
        assertEquals(primaryEnd + 20_000, i.mpfEntries[1].start)
    }

    @Test
    fun onlyALargeThumbnailMayBeDroppedWithoutAsking() {
        assertFalse(MpfImages.classify(info(Jpeg.withPictures(listOf(thumb to 20_000))), ultraHdr = false).hasExtraImages)
        assertFalse(MpfImages.classify(info(Jpeg.withPictures(listOf(JpegStructure.MPF_THUMBNAIL_2 to 90_000))), ultraHdr = false).hasExtraImages)
        // A small depth/disparity image, or a small picture of undefined type, is a picture the user did not agree to lose.
        assertTrue(MpfImages.classify(info(Jpeg.withPictures(listOf(disparity to 20_000))), ultraHdr = false).hasExtraImages)
        assertTrue(MpfImages.classify(info(Jpeg.withPictures(listOf(undefined to 20_000))), ultraHdr = false).hasExtraImages)
        assertTrue(MpfImages.classify(info(Jpeg.withPictures(listOf(undefined to 300_000))), ultraHdr = false).hasExtraImages)
    }

    @Test
    fun anUltraHdrFilesGainMapIsNotExtraEvenWithATinyPreviewBesideIt() {
        // The reviewer's case: a gain map over the old 64 KB limit plus a tiny MPF preview.
        val bytes = Jpeg.withPictures(listOf(undefined to 300_000, thumb to 8_000), xmp = gainXmp(300_000))
        val c = MpfImages.classify(info(bytes), ultraHdr = true)
        assertEquals(MpfImages.Kind.GAIN_MAP, c.pictures[0].kind)
        assertEquals(MpfImages.Kind.THUMBNAIL, c.pictures[1].kind)
        assertFalse(c.hasExtraImages)
    }

    @Test
    fun theGainMapIsFoundByItsDeclaredLengthNotByBeingTheBiggest() {
        // A bigger picture next to the declared 200,000-byte gain map is the extra one.
        val bytes = Jpeg.withPictures(listOf(undefined to 200_000, undefined to 300_000), xmp = gainXmp(200_000))
        val c = MpfImages.classify(info(bytes), ultraHdr = true)
        assertEquals(listOf(MpfImages.Kind.GAIN_MAP, MpfImages.Kind.OTHER), c.pictures.map { it.kind })
        assertTrue(c.hasExtraImages)
        assertEquals(300_000L, c.extra.single().entry.size)
        // Without a declared length the biggest picture is taken for the gain map.
        val noLength = MpfImages.classify(info(Jpeg.withPictures(listOf(undefined to 200_000, undefined to 300_000), xmp = gainXmp(null))), ultraHdr = true)
        assertEquals(listOf(MpfImages.Kind.OTHER, MpfImages.Kind.GAIN_MAP), noLength.pictures.map { it.kind })
    }

    @Test
    fun aPlainFileHasNoGainMapSoItsBigPictureIsExtra() {
        val c = MpfImages.classify(info(Jpeg.withPictures(listOf(undefined to 300_000))), ultraHdr = false)
        assertNull(c.gainMap)
        assertTrue(c.hasExtraImages)
    }

    @Test
    fun aGainMapDeclaredInTheXmpCountsEvenWhenTheFeatureFlagMissedIt() {
        val bytes = Jpeg.withPictures(listOf(undefined to 300_000), xmp = gainXmp(300_000))
        assertFalse(MpfImages.classify(info(bytes), ultraHdr = false).hasExtraImages)
    }

    @Test
    fun theExplainedBytesAreWhatTheAllowedPicturesReallyCover() {
        val bytes = Jpeg.withPictures(listOf(undefined to 300_000, thumb to 8_000), xmp = gainXmp(300_000))
        val i = info(bytes)
        val end = JpegStructure.imageEnd(ArraySource(bytes), i)!!
        val c = MpfImages.classify(i, ultraHdr = true)
        assertEquals(bytes.size.toLong() - end, MpfImages.explainedBytes(c, allowGainMap = true, allowExtra = false, from = end, to = bytes.size.toLong()))
        // The gain map not allowed: only the preview is explained.
        assertEquals(8_000L, MpfImages.explainedBytes(c, allowGainMap = false, allowExtra = false, from = end, to = bytes.size.toLong()))
        // Nothing is explained outside the region asked about.
        assertEquals(0L, MpfImages.explainedBytes(c, allowGainMap = true, allowExtra = true, from = 0, to = end))
    }

    @Test
    fun aHoleBetweenThePrimaryAndThePicturesIsNotExplainedBySizeAlone() {
        // The same bytes in total, but 5,000 of them are nobody's: the index covers 300,000, not the file's 305,000.
        val bytes = Jpeg.withPictures(listOf(undefined to 300_000), xmp = gainXmp(300_000), gap = 5_000)
        val i = info(bytes)
        val end = JpegStructure.imageEnd(ArraySource(bytes), i)!!
        val c = MpfImages.classify(i, ultraHdr = true)
        assertEquals(300_000L, MpfImages.explainedBytes(c, allowGainMap = true, allowExtra = false, from = end, to = bytes.size.toLong()))
        val covered = MpfImages.ranges(c, allowGainMap = true, allowExtra = false)
        assertEquals(SkipReason.EXTRA_DATA, SkipRules.trailing(bytes.size.toLong(), end, null, covered))
        // A hole within the slack some cameras pad with is fine.
        val padded = Jpeg.withPictures(listOf(undefined to 300_000), xmp = gainXmp(300_000), gap = 500)
        val pi = info(padded)
        val pend = JpegStructure.imageEnd(ArraySource(padded), pi)!!
        assertNull(SkipRules.trailing(padded.size.toLong(), pend, null, MpfImages.ranges(MpfImages.classify(pi, ultraHdr = true), allowGainMap = true, allowExtra = false)))
        // The same file when the gain map is not allowed: its bytes are nobody's.
        assertEquals(SkipReason.EXTRA_DATA, SkipRules.trailing(padded.size.toLong(), pend, null, MpfImages.ranges(MpfImages.classify(pi, ultraHdr = true), allowGainMap = false, allowExtra = true)))
    }

    @Test
    fun theVerdictReadsTheSameRule() {
        fun facts(bytes: ByteArray, hdr: Boolean): SkipRules.FileFacts {
            val src = ArraySource(bytes)
            val inf = JpegStructure.read(src)
            val block = inf?.let { ExifBlock.extract(src, it) }
            return SkipRules.FileFacts(inf, MediaFeatures(ultraHdr = hdr), SamsungTrailer.read(src), block?.let(ExifBlock::facts), block != null)
        }
        val tinyPreview = facts(Jpeg.withPictures(listOf(undefined to 300_000, thumb to 8_000), xmp = gainXmp(300_000)), hdr = true)
        assertEquals(SkipRules.Verdict.Convert(portrait = false, ultraHdr = true), SkipRules.fromFile(tinyPreview, Allow.ALL, true))
        val smallDepth = facts(Jpeg.withPictures(listOf(disparity to 20_000)), hdr = false)
        assertEquals(SkipRules.Verdict.Skip(SkipReason.EXTRA_IMAGES), SkipRules.fromFile(smallDepth, Allow(), true))
        assertEquals(SkipRules.Verdict.Convert(portrait = false, extraImages = true), SkipRules.fromFile(smallDepth, Allow(extraImages = true), true))
    }
}

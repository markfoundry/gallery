package com.markfoundry.gallery.data

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPhotoReaderTest {
    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    /** A tiny JPEG: SOI, an EXIF-ish APP1, the XMP APP1 (when given), a fake scan, EOI. */
    private fun jpeg(xmp: String?): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(segment(0xE1, "Exif\u0000\u0000fake".toByteArray()))
        if (xmp != null) out.write(segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray() + xmp.toByteArray()))
        out.write(segment(0xDB, ByteArray(10)))
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 1, 2))
        out.write(ByteArray(300) { (it * 7).toByte() })
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    /** A fake MP4: an ftyp box with a brand, then some bytes. */
    private fun mp4(size: Int = 200): ByteArray {
        val box = byteArrayOf(0, 0, 0, 24) + "ftypmp42".toByteArray() + ByteArray(12)
        return box + ByteArray(size - box.size) { 1 }
    }

    private fun reader(file: ByteArray): (Long, Int) -> ByteArray? = { pos, count ->
        if (pos < 0 || pos >= file.size) null else file.copyOfRange(pos.toInt(), minOf(file.size, pos.toInt() + count))
    }

    private fun locate(file: ByteArray) = MotionPhotoReader.locate(file.copyOf(minOf(file.size, MotionPhotoReader.HEAD_BYTES)), file.size.toLong(), reader(file))

    private fun containerXmp(length: Int) = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
        <rdf:Description xmlns:Camera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/"
          xmlns:Item="http://ns.google.com/photos/1.0/container/item/" Camera:MotionPhoto="1" Camera:MotionPhotoVersion="1"
          Camera:MotionPhotoPresentationTimestampUs="1234567">
          <Container:Directory><rdf:Seq>
            <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>
            <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$length" Item:Padding="0"/></rdf:li>
          </rdf:Seq></Container:Directory>
        </rdf:Description></rdf:RDF></x:xmpmeta>
    """.trimIndent()

    @Test
    fun readsTheXmpPacketFromTheJpegHeader() {
        val xmp = MotionPhotoReader.xmp(jpeg("<x:xmpmeta>hello</x:xmpmeta>"))
        assertEquals("<x:xmpmeta>hello</x:xmpmeta>", xmp)
        assertNull(MotionPhotoReader.xmp(jpeg(null)))
        assertNull(MotionPhotoReader.xmp("not a jpeg".toByteArray()))
        assertNull(MotionPhotoReader.xmp(ByteArray(0)))
    }

    @Test
    fun findsTheVideoOfAGoogleMotionPhoto() {
        val video = mp4()
        val file = jpeg(containerXmp(video.size)) + video
        val e = locate(file)
        assertNotNull(e)
        assertEquals((file.size - video.size).toLong(), e!!.offset)
        assertEquals(video.size.toLong(), e.length)
        assertEquals(1234567L, e.presentationUs)
    }

    @Test
    fun findsTheVideoOfAnOlderMicroVideo() {
        val video = mp4(300)
        val xmp = """<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoVersion="1" GCamera:MicroVideoOffset="${video.size}"/>"""
        val file = jpeg(xmp) + video
        assertEquals((file.size - video.size).toLong(), locate(file)!!.offset)
    }

    @Test
    fun aNormalJpegIsNotAMotionPhoto() {
        val file = jpeg("""<rdf:Description xmp:CreatorTool="Camera"/>""") + mp4()
        assertNull(locate(file))
        assertNull(locate(jpeg(null)))
        assertFalse(MotionPhotoReader.isFlagged("""Camera:MotionPhoto="0""""))
        assertTrue(MotionPhotoReader.isFlagged("""<GCamera:MotionPhoto>1</GCamera:MotionPhoto>"""))
    }

    @Test
    fun aFlaggedPhotoWithoutAVideoHasNone() {
        // The length points into the image, not at an MP4: hidden chip (design 5.9).
        val file = jpeg(containerXmp(100))
        assertNull(locate(file))
    }

    @Test
    fun aWrongLengthFallsBackToTheSamsungMarker() {
        val video = mp4()
        val file = jpeg(containerXmp(7)) + "MotionPhoto_Data".toByteArray() + video + "SEFT trailer".toByteArray()
        val e = locate(file)
        assertNotNull(e)
        val start = file.size - video.size - "SEFT trailer".length
        assertEquals(start.toLong(), e!!.offset)
    }

    @Test
    fun withoutAnyOffsetTheFirstMp4AfterTheImageIsUsed() {
        val video = mp4()
        val file = jpeg("""<rdf:Description Camera:MotionPhoto="1"/>""") + video
        assertEquals((file.size - video.size).toLong(), locate(file)!!.offset)
    }

    @Test
    fun indexOfFindsBytes() {
        val b = "abcabcd".toByteArray()
        assertEquals(3, MotionPhotoReader.indexOf(b, "abcd".toByteArray()))
        assertEquals(-1, MotionPhotoReader.indexOf(b, "x".toByteArray()))
        assertEquals(3, MotionPhotoReader.indexOf(b, "abc".toByteArray(), from = 1))
    }
}

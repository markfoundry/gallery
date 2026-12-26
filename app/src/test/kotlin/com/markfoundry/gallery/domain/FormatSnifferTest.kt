package com.markfoundry.gallery.domain

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** File headers built by hand, as the formats' specs lay them out; every one also cut short. */
class FormatSnifferTest {
    private fun bytes(vararg parts: Any): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) when (p) {
            is String -> out.write(p.toByteArray(Charsets.ISO_8859_1))
            is Int -> out.write(p)
            is ByteArray -> out.write(p)
            is IntArray -> p.forEach { out.write(it) }
            else -> error("bad part $p")
        }
        return out.toByteArray()
    }

    private fun be32(v: Int) = intArrayOf(v ushr 24 and 0xFF, v ushr 16 and 0xFF, v ushr 8 and 0xFF, v and 0xFF)
    private fun le32(v: Int) = intArrayOf(v and 0xFF, v ushr 8 and 0xFF, v ushr 16 and 0xFF, v ushr 24 and 0xFF)

    private fun ftyp(major: String, vararg compatible: String): ByteArray {
        val size = 16 + compatible.size * 4
        return bytes(be32(size), "ftyp", major, be32(0), *compatible)
    }

    /** A GIF with [frames] one-pixel images, each with its graphic control block, and the NETSCAPE loop when asked. */
    private fun gif(frames: Int, loop: Boolean = frames > 1): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(bytes("GIF89a", intArrayOf(1, 0, 1, 0, 0x80, 0, 0), intArrayOf(0, 0, 0, 255, 255, 255)))
        if (loop) out.write(bytes(intArrayOf(0x21, 0xFF, 11), "NETSCAPE2.0", intArrayOf(3, 1, 0, 0, 0)))
        repeat(frames) {
            out.write(bytes(intArrayOf(0x21, 0xF9, 4, 0, 10, 0, 0, 0)))
            out.write(bytes(intArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0)))
            out.write(bytes(intArrayOf(2, 2, 0x4C, 0x01, 0)))
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun webp(chunk: String, flags: Int = 0): ByteArray {
        val body = if (chunk == "VP8X") bytes("VP8X", le32(10), intArrayOf(flags, 0, 0, 0), IntArray(6)) else bytes(chunk, le32(4), IntArray(4))
        return bytes("RIFF", le32(4 + body.size), "WEBP", body)
    }

    private fun png(vararg chunks: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(bytes(intArrayOf(0x89), "PNG", intArrayOf(0x0D, 0x0A, 0x1A, 0x0A)))
        out.write(bytes(be32(13), "IHDR", IntArray(13), be32(0)))
        for (c in chunks) out.write(bytes(be32(0), c, be32(0)))
        return out.toByteArray()
    }

    @Test
    fun stillImagesAreKnownByTheirMagic() {
        assertSame(FormatSupport.JPEG, FormatSniffer.sniff(bytes(intArrayOf(0xFF, 0xD8, 0xFF, 0xE0), "JFIF")).format)
        assertSame(FormatSupport.PNG, FormatSniffer.sniff(png("IDAT")).format)
        assertSame(FormatSupport.BMP, FormatSniffer.sniff(bytes("BM", IntArray(20))).format)
        assertSame(FormatSupport.ICO, FormatSniffer.sniff(bytes(intArrayOf(0, 0, 1, 0, 1, 0), IntArray(16))).format)
        assertSame(FormatSupport.PSD, FormatSniffer.sniff(bytes("8BPS", IntArray(8))).format)
        assertSame(FormatSupport.JXL, FormatSniffer.sniff(bytes(intArrayOf(0xFF, 0x0A), IntArray(8))).format)
        assertSame(FormatSupport.JXL, FormatSniffer.sniff(bytes(be32(12), "JXL ", intArrayOf(0x0D, 0x0A, 0x87, 0x0A))).format)
        assertSame(FormatSupport.TIFF, FormatSniffer.sniff(bytes("II", intArrayOf(42, 0), le32(8))).format)
        assertSame(FormatSupport.TIFF, FormatSniffer.sniff(bytes("MM", intArrayOf(0, 42), be32(8))).format)
        assertSame(FormatSupport.SVG, FormatSniffer.sniff(bytes("<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\">")).format)
    }

    @Test
    fun svgAfterAUtf8ByteOrderMarkIsStillSvg() {
        // Editors on Windows save an SVG with EF BB BF in front; the sniffer reads bytes as Latin-1, so the mark arrives as three characters.
        val svg = bytes(intArrayOf(0xEF, 0xBB, 0xBF), "<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\">")
        assertSame(FormatSupport.SVG, FormatSniffer.sniff(svg).format)
        assertSame(FormatSupport.SVG, FormatSniffer.sniff(bytes(intArrayOf(0xEF, 0xBB, 0xBF), "  <svg viewBox=\"0 0 1 1\"></svg>")).format)
    }

    @Test
    fun gifAnimationIsCountedFromItsFrames() {
        assertEquals(true, FormatSniffer.sniff(gif(3)).animated)
        assertEquals(false, FormatSniffer.sniff(gif(1)).animated)
        // A single frame that still carries the loop block is still one frame.
        assertEquals(false, FormatSniffer.sniff(gif(1, loop = true)).animated)
        assertSame(FormatSupport.GIF, FormatSniffer.sniff(gif(1)).format)
    }

    @Test
    fun aGifCutShortFallsBackToItsLoopBlock() {
        val full = gif(3)
        // Cut inside the second frame: one frame seen, the loop block says it animates.
        val cut = full.copyOf(full.size - 12)
        assertEquals(true, FormatSniffer.sniff(cut).animated)
        // Cut inside the first frame without a loop block: unknown, not "still".
        val one = gif(1, loop = false)
        assertNull(FormatSniffer.sniff(one.copyOf(one.size - 4)).animated)
    }

    @Test
    fun webpAndPngAnimationComesFromTheirHeaders() {
        assertEquals(true, FormatSniffer.sniff(webp("VP8X", flags = 0x02)).animated)
        assertEquals(false, FormatSniffer.sniff(webp("VP8X", flags = 0x10)).animated)
        assertEquals(false, FormatSniffer.sniff(webp("VP8L")).animated)
        assertSame(FormatSupport.WEBP, FormatSniffer.sniff(webp("VP8 ")).format)
        assertEquals(true, FormatSniffer.sniff(png("acTL", "IDAT")).animated)
        assertEquals(false, FormatSniffer.sniff(png("IDAT")).animated)
    }

    @Test
    fun isoMediaFilesAreKnownByTheirBrands() {
        assertSame(FormatSupport.HEIC, FormatSniffer.sniff(ftyp("heic", "mif1", "heic")).format)
        assertEquals(false, FormatSniffer.sniff(ftyp("heic", "mif1", "heic")).animated)
        assertSame(FormatSupport.HEIF, FormatSniffer.sniff(ftyp("mif1", "mif1")).format)
        assertEquals(true, FormatSniffer.sniff(ftyp("msf1", "msf1", "hevc")).animated)
        assertSame(FormatSupport.AVIF, FormatSniffer.sniff(ftyp("avif", "mif1", "avif")).format)
        assertEquals(false, FormatSniffer.sniff(ftyp("avif", "mif1", "avif")).animated)
        assertEquals(true, FormatSniffer.sniff(ftyp("avis", "avis", "msf1")).animated)
        // HEIF that says AVIF among its compatible brands is AVIF.
        assertSame(FormatSupport.AVIF, FormatSniffer.sniff(ftyp("mif1", "mif1", "miaf", "avif")).format)
        assertSame(FormatSupport.MOV, FormatSniffer.sniff(ftyp("qt  ", "qt  ")).format)
        assertSame(FormatSupport.MP4, FormatSniffer.sniff(ftyp("isom", "isom", "iso2", "avc1", "mp41")).format)
        assertSame(FormatSupport.M4A, FormatSniffer.sniff(ftyp("M4A ", "M4A ", "mp42", "isom")).format)
        assertSame(FormatSupport.GP3, FormatSniffer.sniff(ftyp("3gp4", "isom", "3gp4")).format)
        assertSame(FormatSupport.RAWS.first { it.name == "CR3" }, FormatSniffer.sniff(ftyp("crx ", "crx ")).format)
    }

    @Test
    fun videoAndAudioContainersAreKnown() {
        assertSame(FormatSupport.MKV, FormatSniffer.sniff(bytes(intArrayOf(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x82, 0x88), "matroska")).format)
        assertSame(FormatSupport.WEBM, FormatSniffer.sniff(bytes(intArrayOf(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x82, 0x84), "webm")).format)
        assertSame(FormatSupport.AVI, FormatSniffer.sniff(bytes("RIFF", le32(100), "AVI LIST")).format)
        assertSame(FormatSupport.WAV, FormatSniffer.sniff(bytes("RIFF", le32(100), "WAVEfmt ")).format)
        val ts = ByteArray(188 * 2).also { it[0] = 0x47; it[188] = 0x47 }
        assertSame(FormatSupport.TS, FormatSniffer.sniff(ts).format)
        assertSame(FormatSupport.FLV, FormatSniffer.sniff(bytes("FLV", intArrayOf(1, 5, 0, 0, 0, 9))).format)
        assertSame(FormatSupport.MPG, FormatSniffer.sniff(bytes(intArrayOf(0, 0, 1, 0xBA), IntArray(10))).format)
        assertSame(FormatSupport.MP3, FormatSniffer.sniff(bytes("ID3", intArrayOf(4, 0, 0, 0, 0, 0, 0))).format)
        assertSame(FormatSupport.MP3, FormatSniffer.sniff(bytes(intArrayOf(0xFF, 0xFB, 0x90, 0x64), IntArray(8))).format)
        assertSame(FormatSupport.AAC, FormatSniffer.sniff(bytes(intArrayOf(0xFF, 0xF1, 0x50, 0x80), IntArray(8))).format)
        assertSame(FormatSupport.FLAC, FormatSniffer.sniff(bytes("fLaC", IntArray(8))).format)
        assertSame(FormatSupport.OPUS, FormatSniffer.sniff(bytes("OggS", IntArray(24), "OpusHead")).format)
        assertSame(FormatSupport.OGG, FormatSniffer.sniff(bytes("OggS", IntArray(24), intArrayOf(1), "vorbis")).format)
        assertSame(FormatSupport.AMR, FormatSniffer.sniff(bytes("#!AMR\n")).format)
        assertSame(FormatSupport.MIDI, FormatSniffer.sniff(bytes("MThd", be32(6))).format)
    }

    @Test
    fun rawFilesInTiffContainersAreTheirTiffFamily() {
        // CR2 marks itself; other TIFF-based RAW files are a TIFF container whose name says which RAW it is.
        val cr2 = FormatSniffer.sniff(bytes("II", intArrayOf(42, 0), le32(16), "CR", intArrayOf(2, 0)))
        assertSame(FormatSupport.RAWS.first { it.name == "CR2" }, cr2.format)
        assertSame(FormatSupport.RAWS.first { it.name == "ORF" }, FormatSniffer.sniff(bytes("IIRO", IntArray(8))).format)
        assertSame(FormatSupport.RAWS.first { it.name == "RW2" }, FormatSniffer.sniff(bytes("IIU", intArrayOf(0), IntArray(8))).format)
        assertSame(FormatSupport.RAWS.first { it.name == "RAF" }, FormatSniffer.sniff(bytes("FUJIFILMCCD-RAW 0201")).format)
        val tiff = bytes("II", intArrayOf(42, 0), le32(8))
        assertTrue(FormatSniffer.sameContainer(FormatSniffer.sniff(tiff).format!!, FormatSupport.DNG))
        assertTrue(FormatSniffer.sameContainer(FormatSniffer.sniff(tiff).format!!, FormatSupport.RAWS.first { it.name == "ARW" }))
        assertFalse(FormatSniffer.sameContainer(FormatSupport.PNG, FormatSupport.JPEG))
        assertTrue(FormatSniffer.sameContainer(FormatSupport.MP4, FormatSupport.M4V))
        assertTrue(FormatSniffer.sameContainer(FormatSupport.MKV, FormatSupport.WEBM))
    }

    @Test
    fun junkEmptyAndCutFilesAreUnknownNeverACrash() {
        assertNull(FormatSniffer.sniff(ByteArray(0)).format)
        assertNull(FormatSniffer.sniff(byteArrayOf(0x42)).format)
        assertNull(FormatSniffer.sniff(ByteArray(64) { 0x11 }).format)
        assertNull(FormatSniffer.sniff(ByteArray(4096) { (it * 31 + 7).toByte() }).format)
        // Every prefix of every header above parses without throwing.
        val all = listOf(gif(3), webp("VP8X", 2), png("acTL", "IDAT"), ftyp("avis", "msf1"), bytes("RIFF", le32(100), "AVI "), bytes("OggS", IntArray(24), "OpusHead"))
        for (b in all) for (n in 0..b.size) FormatSniffer.sniff(b.copyOf(n))
        // A box size that points past the end, or is zero, is just unknown.
        FormatSniffer.sniff(bytes(be32(Int.MAX_VALUE), "ftyp", "heic"))
        FormatSniffer.sniff(bytes(be32(0), "ftyp"))
    }
}

package com.markfoundry.gallery.domain

/**
 * What a file really is, from its first bytes: the format its header says, and whether it animates (GIF frames,
 * WebP's animation flag, APNG's acTL chunk, AVIF and HEIF sequence brands). Pure and bounded: any input, including
 * an empty, cut or random one, gives an answer and never throws. The info sheet uses it to say "GIF (animated)" and
 * to show a MIME type or extension that disagrees with the content; the viewer to word a failed decode.
 */
object FormatSniffer {
    /** Enough of the file for every check here (a GIF's first frames, an ISO file's ftyp box). */
    const val HEAD_BYTES = 64 * 1024

    /** [format] null: not a format the app knows. [animated] null: the header did not say (cut short, or n/a). */
    data class Sniffed(val format: FileFormat?, val animated: Boolean?)

    private val UNKNOWN = Sniffed(null, null)

    private val tiffFamily = setOf("TIFF", "DNG", "CR2", "NEF", "NRW", "ARW", "PEF", "SRW")
    private val isoFamily = setOf("MP4", "M4V", "MOV", "3GP", "M4A")
    private val families = listOf(tiffFamily, isoFamily, setOf("HEIC", "HEIF"), setOf("MKV", "WebM"), setOf("Ogg", "Opus"))

    /**
     * True when [a] and [b] share one container, so a file of one named as the other is no disagreement: TIFF and
     * the TIFF-based RAW files, the MP4 family, HEIC and HEIF, Matroska and WebM, Ogg and Opus.
     */
    fun sameContainer(a: FileFormat, b: FileFormat): Boolean = a == b || families.any { a.name in it && b.name in it }

    fun sniff(head: ByteArray): Sniffed = try {
        sniffOrNull(head) ?: UNKNOWN
    } catch (_: RuntimeException) {
        // Index arithmetic on a hostile header: unknown, never a crash.
        UNKNOWN
    }

    private fun sniffOrNull(b: ByteArray): Sniffed? {
        if (b.size < 2) return null
        fun s(f: FileFormat, animated: Boolean? = false) = Sniffed(f, animated)
        return when {
            starts(b, 0, 0xFF, 0xD8, 0xFF) -> s(FormatSupport.JPEG)
            starts(b, 0, 0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A) -> s(FormatSupport.PNG, apng(b))
            text(b, 0, "GIF87a") || text(b, 0, "GIF89a") -> s(FormatSupport.GIF, gifAnimated(b))
            text(b, 0, "RIFF") && text(b, 8, "WEBP") -> s(FormatSupport.WEBP, webpAnimated(b))
            text(b, 0, "RIFF") && text(b, 8, "AVI ") -> s(FormatSupport.AVI, null)
            text(b, 0, "RIFF") && text(b, 8, "WAVE") -> s(FormatSupport.WAV, null)
            text(b, 4, "ftyp") -> iso(b)
            starts(b, 0, 0x1A, 0x45, 0xDF, 0xA3) -> s(if (ebmlDocType(b) == "webm") FormatSupport.WEBM else FormatSupport.MKV, null)
            starts(b, 0, 0xFF, 0x0A) || (text(b, 4, "JXL ") && starts(b, 8, 0x0D, 0x0A, 0x87, 0x0A)) -> s(FormatSupport.JXL, null)
            text(b, 0, "FUJIFILMCCD-RAW") -> s(raw("RAF"))
            text(b, 0, "IIRO") || text(b, 0, "IIRS") || text(b, 0, "MMOR") -> s(raw("ORF"))
            starts(b, 0, 'I'.code, 'I'.code, 'U'.code, 0) -> s(raw("RW2"))
            starts(b, 0, 'I'.code, 'I'.code, 42, 0) || starts(b, 0, 'M'.code, 'M'.code, 0, 42) -> s(if (text(b, 8, "CR")) raw("CR2") else FormatSupport.TIFF)
            text(b, 0, "8BPS") -> s(FormatSupport.PSD)
            text(b, 0, "BM") && b.size >= 14 -> s(FormatSupport.BMP)
            starts(b, 0, 0, 0, 1, 0) || starts(b, 0, 0, 0, 2, 0) -> s(FormatSupport.ICO)
            text(b, 0, "FLV") && b.size > 3 && b[3].toInt() == 1 -> s(FormatSupport.FLV, null)
            starts(b, 0, 0, 0, 1, 0xBA) -> s(FormatSupport.MPG, null)
            b.size >= 189 && b[0].toInt() == 0x47 && b[188].toInt() == 0x47 -> s(FormatSupport.TS, null)
            text(b, 0, "fLaC") -> s(FormatSupport.FLAC, null)
            text(b, 0, "OggS") -> s(if (text(b, 28, "OpusHead")) FormatSupport.OPUS else FormatSupport.OGG, null)
            text(b, 0, "#!AMR") -> s(FormatSupport.AMR, null)
            text(b, 0, "MThd") -> s(FormatSupport.MIDI, null)
            text(b, 0, "ID3") -> s(FormatSupport.MP3, null)
            u(b, 0) == 0xFF && (u(b, 1) and 0xF6) == 0xF0 -> s(FormatSupport.AAC, null)
            u(b, 0) == 0xFF && (u(b, 1) and 0xE0) == 0xE0 && (u(b, 1) shr 1 and 3) != 0 -> s(FormatSupport.MP3, null)
            svg(b) -> s(FormatSupport.SVG)
            else -> null
        }
    }

    /** ISO base media (HEIF, AVIF, MP4, MOV, 3GP, M4A, CR3): the ftyp box's major and compatible brands. */
    private fun iso(b: ByteArray): Sniffed? {
        val size = be32(b, 0)
        val end = (if (size in 16..4096) size else 16).coerceAtMost(b.size)
        val brands = ArrayList<String>()
        if (b.size >= 12) brands += str(b, 8, 4)
        var i = 16
        while (i + 4 <= end) {
            brands += str(b, i, 4)
            i += 4
        }
        val major = brands.firstOrNull() ?: return null
        val sequence = brands.any { it == "avis" || it == "msf1" || it == "hevc" || it == "hevx" || it == "hevs" || it == "heis" }
        fun has(vararg any: String) = brands.any { it in any }
        return when {
            major == "crx " -> Sniffed(raw("CR3"), false)
            has("avif", "avis") -> Sniffed(FormatSupport.AVIF, sequence)
            has("heic", "heix", "heim", "heis", "hevc", "hevx", "hevm", "hevs") -> Sniffed(FormatSupport.HEIC, sequence)
            has("mif1", "msf1", "miaf") -> Sniffed(FormatSupport.HEIF, sequence)
            major == "qt  " -> Sniffed(FormatSupport.MOV, null)
            major.startsWith("M4A") || major.startsWith("M4B") -> Sniffed(FormatSupport.M4A, null)
            major.startsWith("M4V") -> Sniffed(FormatSupport.M4V, null)
            major.startsWith("3g") -> Sniffed(FormatSupport.GP3, null)
            else -> Sniffed(FormatSupport.MP4, null)
        }
    }

    /**
     * Counts image descriptors walking the GIF's blocks: two or more = animated, one with the trailer reached = still.
     * Cut short before that: the NETSCAPE loop block says animated, otherwise unknown.
     */
    private fun gifAnimated(b: ByteArray): Boolean? {
        if (b.size < 13) return null
        var i = 13
        val packed = u(b, 10)
        if (packed and 0x80 != 0) i += 3 * (1 shl ((packed and 0x07) + 1))
        var frames = 0
        var loop = false
        while (i < b.size) {
            when (u(b, i)) {
                0x2C -> {
                    frames++
                    if (frames >= 2) return true
                    if (i + 10 > b.size) break
                    val p = u(b, i + 9)
                    i += 10
                    if (p and 0x80 != 0) i += 3 * (1 shl ((p and 0x07) + 1))
                    i += 1 // LZW minimum code size
                    i = skipSubBlocks(b, i) ?: break
                }
                0x21 -> {
                    if (i + 2 > b.size) break
                    if (u(b, i + 1) == 0xFF && i + 14 <= b.size && (text(b, i + 3, "NETSCAPE2.0") || text(b, i + 3, "ANIMEXTS1.0"))) loop = true
                    i = skipSubBlocks(b, i + 2) ?: break
                }
                0x3B -> return false
                else -> return if (loop) true else null
            }
        }
        return if (loop) true else null
    }

    /** The index after a run of GIF data sub-blocks starting at [from], or null when the data ends first. */
    private fun skipSubBlocks(b: ByteArray, from: Int): Int? {
        var i = from
        while (i < b.size) {
            val n = u(b, i)
            if (n == 0) return i + 1
            i += n + 1
        }
        return null
    }

    /** VP8X carries the animation flag (bit 1); VP8 and VP8L files are stills. */
    private fun webpAnimated(b: ByteArray): Boolean? = when {
        text(b, 12, "VP8X") -> if (b.size > 20) u(b, 20) and 0x02 != 0 else null
        text(b, 12, "VP8 ") || text(b, 12, "VP8L") -> false
        else -> null
    }

    /** APNG: an acTL chunk before the first IDAT. */
    private fun apng(b: ByteArray): Boolean? {
        var i = 8
        while (i + 8 <= b.size) {
            val len = be32(b, i)
            val type = str(b, i + 4, 4)
            if (type == "acTL") return true
            if (type == "IDAT") return false
            if (len < 0) return null
            i += 12 + len
        }
        return null
    }

    /** Matroska's DocType ("matroska" or "webm") from the EBML header. */
    private fun ebmlDocType(b: ByteArray): String? {
        val limit = minOf(b.size - 3, 64)
        for (i in 4 until limit) {
            if (u(b, i) == 0x42 && u(b, i + 1) == 0x82) {
                val sizeByte = u(b, i + 2)
                if (sizeByte and 0x80 == 0) return null
                val len = sizeByte and 0x7F
                return if (i + 3 + len <= b.size) str(b, i + 3, len) else null
            }
        }
        return null
    }

    private fun svg(b: ByteArray): Boolean {
        // The bytes are read as Latin-1, so a UTF-8 byte-order mark (EF BB BF) shows as three characters, not as U+FEFF.
        val head = str(b, 0, minOf(b.size, 512)).removePrefix("\u00EF\u00BB\u00BF").trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return (head.startsWith("<?xml") || head.startsWith("<svg") || head.startsWith("<!DOCTYPE svg")) && "<svg" in head
    }

    private fun raw(name: String): FileFormat = FormatSupport.RAWS.first { it.name == name }

    private fun u(b: ByteArray, i: Int): Int = if (i in b.indices) b[i].toInt() and 0xFF else -1

    private fun be32(b: ByteArray, i: Int): Int =
        if (i + 4 > b.size) -1 else (u(b, i) shl 24) or (u(b, i + 1) shl 16) or (u(b, i + 2) shl 8) or u(b, i + 3)

    private fun starts(b: ByteArray, at: Int, vararg values: Int): Boolean {
        if (at + values.size > b.size) return false
        for (k in values.indices) if (u(b, at + k) != values[k]) return false
        return true
    }

    private fun text(b: ByteArray, at: Int, s: String): Boolean {
        if (at < 0 || at + s.length > b.size) return false
        for (k in s.indices) if (u(b, at + k) != s[k].code) return false
        return true
    }

    private fun str(b: ByteArray, at: Int, n: Int): String =
        if (at < 0 || at + n > b.size) "" else String(b, at, n, Charsets.ISO_8859_1)
}

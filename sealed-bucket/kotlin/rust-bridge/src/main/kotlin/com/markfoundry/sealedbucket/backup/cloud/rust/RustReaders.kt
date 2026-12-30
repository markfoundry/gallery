package com.markfoundry.sealedbucket.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.HeaderRead
import com.markfoundry.sealedbucket.ffi.IndexEntry
import com.markfoundry.sealedbucket.ffi.LineRead
import com.markfoundry.sealedbucket.ffi.contentRangeIs as ffiContentRangeIs
import com.markfoundry.sealedbucket.ffi.contentRangeStarts as ffiContentRangeStarts
import com.markfoundry.sealedbucket.ffi.isObjectUrl as ffiIsObjectUrl
import com.markfoundry.sealedbucket.ffi.parseHeader as ffiParseHeader
import com.markfoundry.sealedbucket.ffi.parseLine as ffiParseLine
import com.markfoundry.sealedbucket.ffi.parseSegment as ffiParseSegment
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * The format's readers of what a bucket or a server sends, through the Rust core, in plain Kotlin types: an index line, a whole segment (one
 * call, every row in its answer), an object's header, a `Content-Range` and a presigned object address. Every call passes [RustFormat]'s gate:
 * a library that cannot be used is [FormatUnavailable], never damage, an unreadable segment or "not an address". A text with no UTF-8 form (a
 * lone surrogate, which UniFFI cannot take) is answered here as the core answers bytes that are not UTF-8: damage, or no.
 */
object RustReaders {
    /** One file's entry as the core read it (docs/CLOUD_BACKUP.md section 5). */
    class Entry(
        val id: String,
        val name: String,
        val folder: String,
        val mime: String,
        val size: Long,
        val modifiedMs: Long,
        val takenMs: Long,
        val width: Int,
        val height: Int,
        val privateFolder: Boolean,
        val sha256: String?,
        val thumbnail: Boolean,
        val atMs: Long,
        val rebuilt: Boolean,
    )

    /** What one line is. */
    sealed interface Line {
        class Ok(val entry: Entry) : Line

        /** A line of a newer format: skipped, never guessed at, and not damage. */
        data object Newer : Line

        data object Damaged : Line
    }

    /** A readable segment: its number, the numbers it replaces, its entries in order, and how many of its lines were damaged. */
    class Segment(val seq: Int, val replaces: List<Int>, val entries: List<Entry>, val damaged: Int)

    /** What an object's first 24 bytes are, checked against the kind asked for. */
    sealed interface Header {
        /** One of ours of that kind; [salt] is its 16 bytes. */
        class Ok(val salt: ByteArray) : Header

        /** Shorter than a header, or not `GCB`. */
        data object NotOurs : Header

        data object OtherVersion : Header

        /** Another kind, chunk exponent or reserved byte, or a kind the format does not have. */
        data object OtherKind : Header
    }

    /** One metadata line, as the UTF-8 of [line]. */
    fun parseLine(line: String): Line {
        val bytes = utf8(line) ?: return Line.Damaged
        return when (val r = RustFormat.call { ffiParseLine(bytes) }) {
            is LineRead.Entry -> Line.Ok(entryOf(r.entry))
            LineRead.Newer -> Line.Newer
            LineRead.Damaged -> Line.Damaged
        }
    }

    /** A segment's plaintext read whole, or null when it is unreadable (not UTF-8, or its first non-blank line is not a segment's header). */
    fun parseSegment(plain: ByteArray): Segment? = RustFormat.call { ffiParseSegment(plain) }?.let { s ->
        Segment(s.seq, s.replaces, s.entries.map(::entryOf), s.damaged.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    /** The first 24 bytes of [header] checked as an object of [expectedKind]; a kind no header byte holds is [Header.OtherKind]. */
    fun parseHeader(header: ByteArray, expectedKind: Int): Header {
        if (expectedKind !in 0..255) return Header.OtherKind
        return when (val r = RustFormat.call { ffiParseHeader(header, expectedKind.toUByte()) }) {
            is HeaderRead.Ok -> Header.Ok(r.salt)
            HeaderRead.NotOurs -> Header.NotOurs
            HeaderRead.OtherVersion -> Header.OtherVersion
            HeaderRead.OtherKind -> Header.OtherKind
        }
    }

    /** Whether [header] says exactly bytes [from] to [to] of [total]. */
    fun contentRangeIs(header: String?, from: Long, to: Long, total: Long): Boolean =
        (header == null || utf8(header) != null) && RustFormat.call { ffiContentRangeIs(header, from, to, total) }

    /** Whether [header] says bytes 0 to [count] - 1 of [total], or of any total when [total] is null. */
    fun contentRangeStarts(header: String?, count: Int, total: Long?): Boolean =
        (header == null || utf8(header) != null) && RustFormat.call { ffiContentRangeStarts(header, count.toLong(), total) }

    /** Whether [url] is the https address of the object [name] (`o/<id>`, `t/<id>`, `s/<id>`). */
    fun isObjectUrl(url: String, name: String): Boolean = utf8(url) != null && utf8(name) != null && RustFormat.call { ffiIsObjectUrl(url, name) }

    private fun entryOf(e: IndexEntry) = Entry(
        id = e.id,
        name = e.name,
        folder = e.folder,
        mime = e.mime,
        size = e.size,
        modifiedMs = e.modifiedMs,
        takenMs = e.takenMs,
        width = e.width,
        height = e.height,
        privateFolder = e.privateFolder,
        sha256 = e.sha256,
        thumbnail = e.thumbnail,
        atMs = e.atMs,
        rebuilt = e.rebuilt,
    )

    /** [text] as UTF-8, or null when it has none (a lone surrogate). */
    private fun utf8(text: String): ByteArray? = try {
        val out = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
        ByteArray(out.remaining()).also { out.get(it) }
    } catch (_: CharacterCodingException) {
        null
    }
}

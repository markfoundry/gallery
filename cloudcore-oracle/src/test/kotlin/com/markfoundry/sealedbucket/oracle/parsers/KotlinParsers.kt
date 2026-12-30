package com.markfoundry.sealedbucket.oracle.parsers

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.share.ShareLink
import com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.oracle.backup.cloud.StrictJson
import com.markfoundry.sealedbucket.oracle.backup.cloud.Utf8
import com.markfoundry.sealedbucket.oracle.backup.cloud.contentRangeIs
import com.markfoundry.sealedbucket.oracle.backup.cloud.contentRangeStarts
import com.markfoundry.sealedbucket.oracle.net.ShareAddress
import java.security.MessageDigest
import java.util.Base64
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudEntry as OldEntry

/**
 * The Kotlin readers the Rust ones replaced in stage 1b, as the oracle's copies of trunk 44c47874 (cloudcore-oracle/copy.py): the index line and
 * segment, the header, Content-Range, the strict JSON check and the address check. The package's own readers are Rust now, so reading through them
 * would compare Rust with itself; [PackageParsers] holds those to the host instead. The writers are the package's (still Kotlin): an entry, a
 * segment. The share manifest and the link are the package's ShareManifest.read and ShareLink.parse, which stay Kotlin and have no copy (they need
 * ShareSeal and ShareId, so the whole index): their address check is the package's, Rust since 1b, and the url corpus holds that check to the
 * oracle's. Answers are the differential's canonical text
 * (the text rust/host/src/parse.rs prints). Loaded twice: by the tests' class loader (the JVM's org.json jar) and by [AndroidJson]'s (Android's own
 * org.json, what the phone runs). Only strings, byte arrays and numbers cross between the two, so each copy calls its own org.json.
 */
class KotlinParsers {
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    /** A string as its UTF-8 in base64url; one that holds a lone surrogate (only an escape can make one) is `~` and its UTF-16 units. */
    private fun t(s: String): String = if (hasLoneSurrogate(s)) "~" + s.map { "%04x".format(it.code) }.joinToString("") else b64.encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun dash(s: String?): String = s?.let(::t) ?: "-"

    private fun bit(b: Boolean) = if (b) "1" else "0"

    private fun sha(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun entry(e: OldEntry): String = listOf(
        "E", e.id, t(e.name), t(e.folder), t(e.mime), e.size, e.modifiedMs, e.takenMs, e.width, e.height, bit(e.privateFolder), dash(e.sha256), bit(e.thumbnail), e.atMs, bit(e.rebuilt),
    ).joinToString(" ")

    fun line(text: String): String = when (val l = OldEntry.parseLine(text)) {
        is OldEntry.Companion.Line.Entry -> entry(l.entry)
        OldEntry.Companion.Line.Newer -> "N"
        OldEntry.Companion.Line.Malformed -> "D"
    }

    fun segment(plain: ByteArray): String {
        val s = OldEntry.parseSegment(plain) ?: return "U"
        val all = s.entries.map(::entry)
        val r = if (s.replaces.isEmpty()) "-" else s.replaces.joinToString(",")
        return "S ${s.seq} $r ${s.malformed} ${all.size} ${sha(all.joinToString("\n"))}"
    }

    fun manifest(plain: ByteArray, tier: Int): String = when (val r = ShareManifest.read(plain, if (tier == 1) ShareTier.PRESIGNED else ShareTier.SERVICE)) {
        is ShareManifest.Read.Ok -> {
            val m = r.manifest
            val items = m.items.map { i ->
                listOf(
                    "I", i.id, t(i.name), t(i.mime), i.size, i.width, i.height, i.takenMs, b64.encodeToString(i.original), i.thumb?.let(b64::encodeToString) ?: "-",
                    dash(i.urls?.original), dash(i.urls?.thumb),
                ).joinToString(" ")
            }
            "M ${m.createdMs} ${m.endMs} ${dash(m.title)} ${items.size} ${sha(items.joinToString("\n"))}"
        }
        ShareManifest.Read.Newer -> "N"
        ShareManifest.Read.Damaged -> "D"
    }

    /** [text] is the whole link, `https://<viewer>/#<fragment>`. */
    fun link(text: String): String {
        val l = ShareLink.parse(text) ?: return "X"
        return "L ${l.tier.number} ${b64.encodeToString(l.s())} ${l.id.hex} ${dash(l.manifestUrl)}"
    }

    fun url(url: String, name: String): String = if (ShareAddress.isObjectUrl(url, name)) "T" else "F"

    fun range(text: String, from: Long, to: Long, total: Long): String = if (contentRangeIs(text, from, to, total)) "T" else "F"

    /** [total] below 0 is "any total" (null), the form with no Rust twin. */
    fun rangeStarts(text: String, count: Int, total: Long): String = if (contentRangeStarts(text, count, total.takeIf { it >= 0 })) "T" else "F"

    /** `X` for the refusal the callers catch ([CloudCryptoException]), `XI` for any other exception. */
    fun header(bytes: ByteArray, kind: Int): String = try {
        "H " + b64.encodeToString(CloudFormat.parseHeader(bytes, kind))
    } catch (_: CloudCryptoException) {
        "X"
    } catch (_: Exception) {
        "XI"
    }

    fun json(bytes: ByteArray): String = if (Utf8.strict(bytes)?.let(StrictJson::isValid) == true) "T" else "F"

    /** The entry [spec] (the canonical `E ...` text, every string valid) as this loader's org.json writes it ([CloudEntry.toJson]). */
    fun write(spec: String, withHash: Boolean): String = entryOf(spec).toJson(withHash)

    /** A segment as [CloudEntry.segment] writes it: [specs] joined by `\n`, [replaces] joined by `,`. */
    fun writeSegment(seq: Int, specs: String, replaces: String): ByteArray =
        CloudEntry.segment(seq, specs.split('\n').filter { it.isNotEmpty() }.map(::entryOf), replaces.split(',').filter { it.isNotEmpty() }.map { it.toInt() })

    private fun entryOf(spec: String): CloudEntry {
        val f = spec.split(' ')
        fun s(i: Int) = String(Base64.getUrlDecoder().decode(f[i]), Charsets.UTF_8)
        return CloudEntry(
            id = f[1], name = s(2), folder = s(3), mime = s(4), size = f[5].toLong(), modifiedMs = f[6].toLong(), takenMs = f[7].toLong(),
            width = f[8].toInt(), height = f[9].toInt(), privateFolder = f[10] == "1", sha256 = if (f[11] == "-") null else s(11), thumbnail = f[12] == "1",
            atMs = f[13].toLong(), rebuilt = f[14] == "1",
        )
    }

    companion object {
        fun hasLoneSurrogate(s: String): Boolean {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) i += 2
                else if (Character.isSurrogate(c)) return true
                else i++
            }
            return false
        }
    }
}

package com.markfoundry.sealedbucket.oracle.parsers

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry.Companion.Line
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.contentRangeIs
import com.markfoundry.sealedbucket.backup.cloud.contentRangeStarts
import com.markfoundry.sealedbucket.net.ShareAddress
import java.security.MessageDigest
import java.util.Base64

/**
 * The package's readers as the app calls them since stage 1b (Kotlin wrappers over the Rust core through UniFFI), answering in the canonical text
 * of rust/host/src/parse.rs. The host calls gcb_core directly, so P must equal R on every case: a difference is the wrappers' or the bindings'
 * (a field in another's place, a verdict mapped to another, a number cut), and no class explains one. Only in the tests' own class loader.
 */
class PackageParsers {
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    private fun t(s: String) = b64.encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun bit(b: Boolean) = if (b) "1" else "0"

    private fun entry(e: CloudEntry): String = listOf(
        "E", e.id, t(e.name), t(e.folder), t(e.mime), e.size, e.modifiedMs, e.takenMs, e.width, e.height, bit(e.privateFolder), e.sha256?.let(::t) ?: "-", bit(e.thumbnail), e.atMs,
        bit(e.rebuilt),
    ).joinToString(" ")

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** The answer for [c], or null for a reader the package does not have in Rust (json, the manifest, the link) or a case with no Rust twin. */
    fun answer(c: Case): String? {
        if (!c.rustTwin) return null
        val text by lazy { String(c.input, Charsets.UTF_8) }
        return when (c.what) {
            "line" -> when (val l = CloudEntry.parseLine(text)) {
                is Line.Entry -> entry(l.entry)
                Line.Newer -> "N"
                Line.Malformed -> "D"
            }
            "segment" -> CloudEntry.parseSegment(c.input)?.let { s ->
                val all = s.entries.map(::entry)
                "S ${s.seq} ${if (s.replaces.isEmpty()) "-" else s.replaces.joinToString(",")} ${s.malformed} ${all.size} ${sha(all.joinToString("\n"))}"
            } ?: "U"
            "url" -> if (ShareAddress.isObjectUrl(text, c.args[0])) "T" else "F"
            "range" -> if (contentRangeIs(text, c.args[0].toLong(), c.args[1].toLong(), c.args[2].toLong())) "T" else "F"
            "starts" -> if (contentRangeStarts(text, c.args[0].toInt(), c.args[1].toLong().takeIf { it >= 0 })) "T" else "F"
            "header" -> try {
                "H " + b64.encodeToString(CloudFormat.parseHeader(c.input, c.args[0].toInt()))
            } catch (_: CloudCryptoException) {
                "X"
            }
            else -> null
        }
    }
}

package com.markfoundry.sealedbucket.oracle.diff

import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.oracle.vault.RecoveryCode
import kotlin.random.Random

/**
 * Seeded inputs. kotlin.random's generator is the same on every platform, so a seed names the same cases on the Mac and on the phone.
 * Every key here is made from the seed at run time; nothing is a real key.
 */
class Gen(val seed: Long) {
    val r = Random(seed)

    fun bytes(n: Int): ByteArray = r.nextBytes(n)
    fun chance(p: Double) = r.nextDouble() < p
    fun <T> pick(xs: List<T>): T = xs[r.nextInt(xs.size)]
    fun int(until: Int) = r.nextInt(until)

    /** Text pieces chosen to cross a bridge badly: controls, Latin-1, a no-break space, combining marks, bidi, emoji pairs, lone surrogates. */
    private val pieces = listOf(
        "a", "Z", "0", "9", " ", "  ", "-", "_", ".", "~", "/", "//", "\\", "\"", "'", "%", "%2F", "+", "=", "&", "?", "#", ":", ";", ",", "*", "@", "!", "$", "(", ")", "[", "]", "{", "}",
        "\u0000", "\u0001", "\t", "\n", "\r", "\u001c", "\u001f", "\u007f", "\u0085", " ", "é", "ß", "ÿ", "ı", "ſ",
        "é", "Ω", "Ж", "漢字", "　", " ", "​", "‏", "‮", "﻿", "�", "￿",
        "😀", "􏿿", "\ud800", "\udc00", "\ud83d", "IMG_", "DCIM/Camera/", ".jpg",
    )

    private val clean = pieces.filter { p -> p.none { it.isSurrogate() } || p.length == 2 && p[0].isHighSurrogate() && p[1].isLowSurrogate() }

    /** Up to [max] pieces; [surrogates] false keeps it valid UTF-16 (a lone surrogate cannot be UTF-8). */
    fun text(max: Int, surrogates: Boolean = true): String = buildString {
        val from = if (surrogates) pieces else clean
        repeat(r.nextInt(max + 1)) { append(if (chance(0.3)) ('a' + r.nextInt(26)).toString() else pick(from)) }
    }

    fun ascii(n: Int, alphabet: String = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"): String = buildString { repeat(n) { append(alphabet[r.nextInt(alphabet.length)]) } }

    /** Sizes at every chunk boundary of [chunk], then a few anywhere below 4 chunks. */
    fun boundaries(chunk: Int): List<Int> = listOf(0, 1, 2, 15, 16, 17, chunk - 1, chunk, chunk + 1, 2 * chunk - 1, 2 * chunk, 2 * chunk + 1, 3 * chunk + 7)

    fun size(chunk: Int, big: Boolean): Int = when {
        chance(0.5) -> pick(boundaries(chunk)).let { if (!big && it > 2 * chunk + 1) chunk + 1 else it }
        chance(0.5) -> r.nextInt(64)
        else -> r.nextInt(if (big) 3 * chunk + 8 else 2 * chunk + 2)
    }

    /** How the content is pushed: once, in random writes of 1 byte to 3 MiB (log-scaled), one chunk at a time, chunk - 1 or + 1 strides, or byte by byte. */
    fun writes(size: Int, chunk: Int): IntArray {
        if (size == 0) return if (chance(0.5)) IntArray(0) else intArrayOf(0)
        val stride = when (r.nextInt(6)) {
            0 -> return intArrayOf(size)
            1 -> chunk
            2 -> chunk - 1
            3 -> chunk + 1
            4 -> if (size <= 70_000) 1 else 0
            else -> 0
        }
        val out = ArrayList<Int>()
        var left = size
        while (left > 0) {
            val w = if (stride > 0) stride else (1 shl r.nextInt(23)).let { 1 + r.nextInt(it) }.coerceAtMost(3 shl 20)
            val take = minOf(w, left)
            out.add(take)
            left -= take
        }
        return out.toIntArray()
    }

    fun ikmFor(kind: Int): ByteArray = when {
        kind == CloudFormat.KIND_KEY -> bytes(16)
        chance(0.02) -> ByteArray(32)
        else -> bytes(32)
    }

    fun idFor(kind: Int): ByteArray = when (kind) {
        CloudFormat.KIND_INDEX, CloudFormat.KIND_SHARE, CloudFormat.KIND_USER_DATA -> bytes(16).copyOf(32)
        CloudFormat.KIND_KEY -> ByteArray(32)
        else -> bytes(32)
    }

    fun salt(): ByteArray = when (r.nextInt(20)) {
        0 -> ByteArray(16)
        1 -> ByteArray(16) { -1 }
        else -> bytes(16)
    }

    fun long(): Long = when (r.nextInt(8)) {
        0 -> 0L
        1 -> -1L
        2 -> Long.MIN_VALUE
        3 -> Long.MAX_VALUE
        4 -> -r.nextLong(1L shl 45)
        else -> r.nextLong(1L shl 45)
    }

    /** An entry's block JSON as the writer makes it (CloudEntry.blockJson): odd names and folders, and times on both sides of 1970. */
    fun entryBlock(id: ByteArray, size: Int): ByteArray = CloudEntry(
        id = hex(id),
        name = text(if (chance(0.1)) 400 else 30),
        folder = text(if (chance(0.1)) 400 else 12),
        mime = pick(listOf("image/jpeg", "video/mp4", "", text(4))),
        size = size.toLong(),
        modifiedMs = long(),
        takenMs = long(),
        width = r.nextInt(),
        height = r.nextInt(10_000),
        privateFolder = chance(0.2),
        sha256 = null,
        thumbnail = chance(0.5),
        atMs = long(),
        rebuilt = chance(0.1),
    ).blockJson()

    /** A metadata block's text that is not an entry: 0 to 2,046 bytes of valid UTF-8 (cut on a character), or the edges 2,045 and 2,046. */
    fun freeMeta(): ByteArray {
        val want = when (r.nextInt(6)) {
            0 -> 0
            1 -> 2046
            2 -> 2045
            else -> r.nextInt(2047)
        }
        val sb = StringBuilder()
        while (sb.toString().toByteArray(Charsets.UTF_8).size < want) sb.append(text(40, surrogates = false))
        var t = sb.toString()
        while (t.toByteArray(Charsets.UTF_8).size > want) t = t.substring(0, t.offsetByCodePoints(0, t.codePointCount(0, t.length) - 1))
        return t.toByteArray(Charsets.UTF_8)
    }

    fun sealCase(kind: Int, big: Boolean): SealCase {
        val chunk = CloudFormat.chunkSize(kind)
        val size = when (kind) {
            CloudFormat.KIND_KEY -> if (chance(0.8)) 33 else size(chunk, false)
            else -> size(chunk, big)
        }
        val id = idFor(kind)
        val plain = if (kind == CloudFormat.KIND_KEY && size == 33) byteArrayOf(1) + bytes(32) else bytes(size)
        val meta = if (kind != CloudFormat.KIND_ORIGINAL) null else if (chance(0.7)) entryBlock(id, size) else freeMeta()
        // Now and then a promised length one off: every sealer must refuse to finish it.
        val promised = size.toLong() + if (chance(0.05)) (if (size > 0 && chance(0.5)) -1 else 1) else 0
        return SealCase(kind, ikmFor(kind), id, plain, meta, salt(), writes(size, chunk), "kind $kind size $size meta ${meta?.size} promised $promised", promised)
    }

    // ---- SigV4 ----

    private fun date(): String {
        val ms = r.nextLong(4_102_444_800_000L)
        val d = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC)
        val good = String.format(java.util.Locale.ROOT, "%04d%02d%02dT%02d%02d%02dZ", d.year, d.monthValue, d.dayOfMonth, d.hour, d.minute, d.second)
        // Now and then one the signers must refuse alike, or that only one checks (a letter where a digit goes).
        return when (r.nextInt(40)) {
            0 -> good.substring(0, 15)
            1 -> good.replaceRange(3, 4, "x")
            2 -> good.replace('T', 't')
            else -> good
        }
    }

    fun path(): String = buildString {
        append('/')
        repeat(r.nextInt(5)) {
            if (it > 0) append('/')
            append(if (chance(0.5)) ascii(1 + r.nextInt(8)) else text(6))
        }
        if (chance(0.1)) append('/')
    }

    private fun value(): String = when (r.nextInt(10)) {
        0 -> ""
        1 -> "  " + ascii(5) + "   " + ascii(3) + " "
        2 -> pick(listOf("\t", "\u001c", "\u001f", "\u0085", " ", "　", " ", "\n", "\r")) + ascii(4) + pick(listOf("\t", " ", "\u001f", "\u0085", " ", "　", ""))
        3 -> text(8, surrogates = false)
        else -> ascii(1 + r.nextInt(20), "abcdefghijklmnopqrstuvwxyz0123456789-_.~/=+&%: ")
    }

    private fun headerName(): String = when (r.nextInt(12)) {
        0 -> "X-Amz-Meta-" + text(3, surrogates = false)
        1 -> "Content-Type"
        2 -> "content-MD5"
        3 -> "Range"
        4 -> "x-amz-date"
        5 -> "X-AMZ-CONTENT-SHA256"
        else -> "x-" + ascii(1 + r.nextInt(10), "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ-")
    }

    private fun host(): String = when (r.nextInt(8)) {
        0 -> " s3.eu-central-003.backblazeb2.com "
        1 -> "127.0.0.1:" + r.nextInt(65536)
        2 -> ascii(6) + ".s3.amazonaws.com"
        else -> "s3." + ascii(4, "abcdefghijklmnopqrstuvwxyz") + "-" + r.nextInt(10) + ".example"
    }

    private fun region() = if (chance(0.9)) pick(listOf("us-east-1", "eu-central-003", "us-west-002", "auto")) else text(4, surrogates = false)

    fun signCase(i: Int): SignCase {
        val headers = ArrayList<Pair<String, String>>()
        if (!chance(0.02)) headers.add((if (chance(0.5)) "host" else "Host") to host())
        repeat(r.nextInt(5)) { headers.add(headerName() to value()) }
        headers.shuffle(r)
        val query = ArrayList<Pair<String, String>>()
        repeat(r.nextInt(5)) { query.add((if (chance(0.7)) pick(listOf("uploadId", "partNumber", "list-type", "prefix", "delimiter", "continuation-token", "max-keys")) else text(4)) to value()) }
        if (query.isNotEmpty() && chance(0.3)) query.add(query[0].first to value())
        val payload = pick(listOf("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "UNSIGNED-PAYLOAD", hex(bytes(32))))
        return SignCase(ascii(12 + r.nextInt(14)), ascii(31, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789+/"), region(),
            pick(listOf("GET", "PUT", "POST", "DELETE", "HEAD")), path(), query, headers, payload, date(), "sign case $i")
    }

    /**
     * Named edge cases, run before the random ones: each changes one thing of a plain request (a header value's ends, a header name's case,
     * the order of two non-ASCII names, a date with a letter, a lone surrogate in the path), so a difference names its cause.
     */
    fun fixedSignCases(): List<SignCase> {
        fun case(label: String, headers: List<Pair<String, String>> = emptyList(), path: String = "/bucket/o/abc", date: String = "20261230T023000Z", query: List<Pair<String, String>> = emptyList()) =
            SignCase(ascii(20), ascii(31), "eu-central-003", "PUT", path, query, listOf("host" to "s3.eu-central-003.example") + headers, "UNSIGNED-PAYLOAD", date, label)
        return listOf(
            case("plain"),
            case("value ends with U+001F", listOf("x-amz-meta-a" to "v\u001f")),
            case("value starts with U+001C", listOf("x-amz-meta-a" to "\u001cv")),
            case("value starts with U+0085", listOf("x-amz-meta-a" to "\u0085v")),
            case("value ends with U+00A0", listOf("x-amz-meta-a" to "v\u00a0")),
            case("value ends with U+3000", listOf("x-amz-meta-a" to "v\u3000")),
            case("value ends with a tab", listOf("x-amz-meta-a" to "v\t")),
            case("inner spaces", listOf("x-amz-meta-a" to "a   b  c")),
            case("non-ASCII capital in a name", listOf("x-amz-meta-\u03a9" to "v")),
            case("names U+FFFD and U+1F600", listOf("x-amz-meta-\ufffd" to "1", "x-amz-meta-\ud83d\ude00" to "2")),
            case("host twice in two cases", listOf("Host" to "other.example")),
            case("date with a letter", date = "2026x230T023000Z"),
            case("lone surrogate in the path", path = "/bucket/o/\ud800x"),
            case("query name twice", query = listOf("a" to "2", "a" to "1", "b" to "")),
        )
    }

    fun fixedPresignCases(): List<PresignCase> = listOf(
        PresignCase(ascii(20), ascii(31), "us-east-1", "s3.example", "/b/k", "20261230T023000Z", 3600, "plain"),
        PresignCase(ascii(20), ascii(31), "us-east-1", " s3.example ", "/b/k", "20261230T023000Z", 3600, "host with spaces around"),
        PresignCase(ascii(20), ascii(31), "us-east-1", "s3.example", "/b/k", "2026123xT023000Z", 3600, "date with a letter"),
        PresignCase(ascii(20), ascii(31), "us-east-1", "s3.example", "/b/\udc00", "20261230T023000Z", 3600, "lone surrogate in the path"),
    )

    fun presignCase(i: Int): PresignCase {
        val expires = when (r.nextInt(10)) {
            0 -> 1L
            1 -> 604_800L
            2 -> 0L
            3 -> 604_801L
            else -> 1L + r.nextLong(604_800L)
        }
        val path = if (chance(0.03)) "no-slash" + path() else path()
        return PresignCase(ascii(12 + r.nextInt(14)), ascii(31), region(), host(), path, date(), expires, "presign case $i")
    }

    // ---- codes ----

    /** The typed codes every run checks, whatever the seed: each edge of the known classes and their neighbours. */
    fun fixedTypedCodes(code: String, vault: String): List<String> {
        val bare = vault.lowercase().replace("-", "")
        return listOf(
            " \r\n$bare\r\n", " \n$bare\n", "$bare\r", vault.replace("-", "\r"), code.replace("-", "\r\n"),
            code.replaceRange(5, 5, "\ud800"), code.replaceRange(5, 5, "\udc00"), code.replaceRange(5, 5, "😀"), code.replaceRange(5, 5, "ı"),
            "😀" + code, code + "\ud83d",
        )
    }

    /** A code as typed: lower case, separators a paste brings, look-alikes, a dropped, added, swapped or changed character, a Vault code, odd characters. */
    fun typedCode(code: String, vault: String): String {
        var t = if (chance(0.15)) vault else code
        val noise = r.nextInt(12)
        if (noise == 0) return t
        val cs = StringBuilder(t)
        when (noise) {
            1 -> return t.lowercase()
            2 -> return t.replace("-", pick(listOf(" ", "", "\t", "\n", "\r\n", "  ", "--")))
            3 -> return t.replace('0', 'O').replace('1', pick(listOf('I', 'L', 'i', 'l')))
            4 -> if (cs.isNotEmpty()) cs.deleteCharAt(r.nextInt(cs.length))
            5 -> cs.insert(r.nextInt(cs.length + 1), RecoveryCode.ALPHABET[r.nextInt(32)])
            6 -> { val i = r.nextInt(cs.length - 1); val c = cs[i]; cs.setCharAt(i, cs[i + 1]); cs.setCharAt(i + 1, c) }
            7 -> { val i = r.nextInt(cs.length); cs.setCharAt(i, RecoveryCode.ALPHABET[r.nextInt(32)]) }
            8 -> cs.insert(r.nextInt(cs.length + 1), pick(listOf("ı", "ſ", "０", " ", "😀", "U", "u", "\ud800", "\u0000", "\r", "　", "K")))
            9 -> return " \r\n" + t.lowercase().replace("-", "") + "\r\n"
            10 -> return pick(listOf("", "-", t + t, t.substring(0, 4), ascii(32, RecoveryCode.ALPHABET)))
            else -> return t.replace("-", "").chunked(1 + r.nextInt(8)).joinToString(pick(listOf(" ", "-", "\r", "\t")))
        }
        t = cs.toString()
        return t
    }
}

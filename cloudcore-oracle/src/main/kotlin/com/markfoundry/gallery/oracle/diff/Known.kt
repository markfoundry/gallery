package com.markfoundry.gallery.oracle.diff

/**
 * Differences already reported (coord-8 STATUS 02:42, tmp/progress.md) and waiting for a decision by the Rust or wrapper builders. Each class
 * is a narrow test of the INPUT (and, where it helps, of the two answers): a case that also differs for another reason still matches, but
 * one that does not have the odd input is never hidden. The run counts them apart; the gate before the phone needs them settled.
 */
object Known {
    /** Rust's `str::trim` (Unicode White_Space). Kotlin's `String.trim()` uses `Char.isWhitespace` instead. */
    private val rustSpace = setOf('\t', '\n', '\u000b', '\u000c', '\r', ' ', '\u0085', ' ', ' ', ' ', ' ', ' ', ' ', '　') + (' '..' ')

    private fun rustTrim(v: String) = v.trim { it in rustSpace }

    private fun asciiLower(n: String) = buildString { for (c in n) append(if (c in 'A'..'Z') c + 32 else c) }

    /** The header names a Kotlin signer signs (a Map: a name given twice is one entry), lower-cased as each side does. */
    private fun names(c: SignCase) = LinkedHashMap<String, String>().also { m -> c.headers.forEach { m[it.first] = it.second } }.keys

    private fun utf8Order(a: String, b: String): Int {
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) if (x[i] != y[i]) return (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
        return x.size - y.size
    }

    private fun digitsDate(d: String) = d.length == 16 && d.withIndex().all { (i, c) -> if (i == 8) c == 'T' else if (i == 15) c == 'Z' else c in '0'..'9' }
    private fun kotlinDate(d: String) = d.length == 16 && d[8] == 'T' && d.endsWith("Z")

    fun sign(c: SignCase): String? = when {
        c.headers.any { it.second.trim() != rustTrim(it.second) } -> "S1 header value trim set (Kotlin trims U+001C..U+001F, Rust U+0085)"
        names(c).any { it.lowercase() != asciiLower(it) } -> "S2 non-ASCII capital in a header name (Kotlin Unicode lowercase, Rust ASCII)"
        names(c).map { it.lowercase() }.distinct().let { n -> n.sorted() != n.sortedWith(::utf8Order) } -> "S3 header names sorted by UTF-16 (Kotlin) or by bytes (Rust)"
        kotlinDate(c.date) && !digitsDate(c.date) -> "S4 a date with a non-digit (Kotlin signs it, Rust refuses)"
        else -> null
    }

    private fun signatureOf(shown: String) = Regex("signature=([0-9a-f]{64})").find(shown)?.groupValues?.get(1)

    fun presign(c: PresignCase, oracle: String, subject: String): String? = when {
        kotlinDate(c.date) && !digitsDate(c.date) -> "S4 a date with a non-digit (Kotlin signs it, Rust refuses)"
        c.host != c.host.trim() && signatureOf(oracle) != null && signatureOf(oracle) == signatureOf(subject) -> "S5 presigned URL keeps (Kotlin) or trims (Rust) spaces around the host"
        else -> null
    }

    fun code(typed: String, oracle: String, subject: String): String? = when {
        '\r' in typed && oracle == Verdict.CHECKSUM && subject == Verdict.VAULT -> "C1 a Vault code with a CR: Kotlin BadChecksum, Rust VaultCode"
        typed.indices.any { i -> typed[i].isSurrogate() && !(typed[i].isHighSurrogate() && i + 1 < typed.length && typed[i + 1].isLowSurrogate()) && !(typed[i].isLowSurrogate() && i > 0 && typed[i - 1].isHighSurrogate()) } &&
            subject.startsWith("refused") -> "C2 a lone surrogate in a typed code cannot cross UniFFI (Kotlin answers BadCharacter)"
        Regex("char:U\\+D[89AB][0-9A-F]{2}").matches(oracle) && Regex("char:U\\+[0-9A-F]{5,6}").matches(subject) -> "C3 a bad character outside the BMP: Kotlin names its first UTF-16 unit, Rust the character"
        else -> null
    }

    fun keyObject(zeroM: Boolean, oracle: String, subject: String): String? =
        if (zeroM && subject.startsWith("refused") && oracle.trim('0').isEmpty()) "K1 a key object holding 32 zero bytes: Kotlin's unwrapMaster returns it, Rust refuses (Kotlin checks CloudRepo.usable at its callers)" else null
}

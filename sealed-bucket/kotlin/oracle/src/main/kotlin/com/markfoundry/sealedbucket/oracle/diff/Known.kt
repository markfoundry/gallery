package com.markfoundry.sealedbucket.oracle.diff

/**
 * Differences reported (coord-8 STATUS) and settled by the rule that the Kotlin code is the reference for anything the app sends or
 * receives. Each class is a narrow test of the INPUT (and, where it helps, of the two answers): a case that also differs for another
 * reason still matches, but one that does not have the odd input is never hidden. The run counts them apart.
 *
 * - S1 to S5 (signing): on input no app path signs (S3Client signs Range digits, a fixed Content-Type and a base64url tag, a host
 *   BucketEndpoint.host has checked, dates from fixed formatters). **Kotlin answer is the specification**; Rust is left as it is.
 * - C2, C3 (a typed code at the bridge): reachable by pasting; not a Rust answer but the raw bindings' (UniFFI cannot lower an ill-formed
 *   string; Rust names a whole character where Kotlin's BadCharacter holds one UTF-16 unit). The Kotlin wrapper answers both as Kotlin
 *   does: the characters are checked in Kotlin before the call, so only alphabet text crosses.
 * - Fixed in Rust, so no longer a class here (a return shows as a difference): C1, a Vault code with a CR (rust/core code::parse), and
 *   K1, a key object holding 32 zero bytes (rust/ffi open_key_object returns them as Kotlin's unwrapMaster does).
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
    private fun rustRefusesDate(d: String) = kotlinDate(d) && !digitsDate(d)
    private const val S4 = "S4 a date with a non-digit (Kotlin signs it, Rust refuses): Kotlin answer is the specification"

    /**
     * By cause: when [subject] (the subject's answer as the run shows it) is a refusal and the date is one Rust refuses, the refusal is the
     * date's (S4) whatever else the case holds, so an odd name next to it does not file it under S2 or S3.
     */
    fun sign(c: SignCase, subject: String? = null): String? = when {
        subject?.startsWith("refused") == true && rustRefusesDate(c.date) -> S4
        c.headers.any { it.second.trim() != rustTrim(it.second) } -> "S1 header value trim set (Kotlin trims U+001C..U+001F, Rust U+0085): Kotlin answer is the specification"
        names(c).any { it.lowercase() != asciiLower(it) } -> "S2 non-ASCII capital in a header name (Kotlin Unicode lowercase, Rust ASCII): Kotlin answer is the specification"
        names(c).map { it.lowercase() }.distinct().let { n -> n.sorted() != n.sortedWith(::utf8Order) } -> "S3 header names sorted by UTF-16 (Kotlin) or by bytes (Rust): Kotlin answer is the specification"
        rustRefusesDate(c.date) -> S4
        else -> null
    }

    private fun signatureOf(shown: String) = Regex("signature=([0-9a-f]{64})").find(shown)?.groupValues?.get(1)

    fun presign(c: PresignCase, oracle: String, subject: String): String? = when {
        rustRefusesDate(c.date) -> S4
        c.host != c.host.trim() && signatureOf(oracle) != null && signatureOf(oracle) == signatureOf(subject) -> "S5 presigned URL keeps (Kotlin) or trims (Rust) spaces around the host: Kotlin answer is the specification"
        else -> null
    }

    /** C2 and C3 hold for the raw bindings only ([rawBindings]): any other subject (the wrappers after the swap) must answer as Kotlin. */
    fun code(typed: String, oracle: String, subject: String, rawBindings: Boolean): String? = when {
        !rawBindings -> null
        typed.indices.any { i -> typed[i].isSurrogate() && !(typed[i].isHighSurrogate() && i + 1 < typed.length && typed[i + 1].isLowSurrogate()) && !(typed[i].isLowSurrogate() && i > 0 && typed[i - 1].isHighSurrogate()) } &&
            subject.startsWith("refused") -> "C2 a lone surrogate in a typed code cannot cross UniFFI (Kotlin answers BadCharacter): the wrapper answers it"
        Regex("char:U\\+D[89AB][0-9A-F]{2}").matches(oracle) && Regex("char:U\\+[0-9A-F]{5,6}").matches(subject) -> "C3 a bad character outside the BMP: Kotlin names its first UTF-16 unit, Rust the character: the wrapper answers it"
        else -> null
    }
}

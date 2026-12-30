package com.markfoundry.sealedbucket.oracle.parsers

import kotlin.random.Random

/** One case: what the Kotlin reader gets ([input], or [kotlinText] for a link) and what the Rust one gets, the mutations it went through, and what it must read as when it is a writer's own output. */
class Case(
    val what: String,
    val input: ByteArray,
    val args: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val kotlinText: String? = null,
    val rustWhat: String = what,
    val rustArgs: List<String> = args,
    /** False: the Kotlin reader has no Rust twin for this form (it is counted, not compared). */
    val rustTwin: Boolean = true,
    /** The answer every reader must give (a writer's untouched output), or null. */
    val expected: String? = null,
)

/** A JSON value to write in many spellings. [JRaw] is written as it is (an escape, a lenient form, anything). */
sealed interface J
data class JStr(val s: String) : J
data class JNum(val raw: String) : J
data class JBool(val b: Boolean) : J
data object JNull : J
data class JArr(val xs: List<J>) : J
data class JObj(val fields: List<Field>) : J
data class JRaw(val text: String) : J

/** A field; [rawKey] is the key as written, quotes included (an escaped spelling, a single-quoted or bare key). */
data class Field(val key: String, val value: J, val rawKey: String? = null)

/**
 * How strings are escaped: as Rust and the manifest writer do, as Android's org.json (`/` as `\/`, the short forms, other control characters as
 * `\u00xx`: read from the API 37 layoutlib's JSONStringer), as the JVM's, or every non-alphanumeric as `\uXXXX`.
 */
enum class Esc { MINIMAL, ANDROID, JVM, ALL }

class Style(val esc: Esc, private val r: Random, private val spaces: List<String> = emptyList(), private val gap: Double = 0.0) {
    fun ws(): String = if (spaces.isNotEmpty() && r.nextDouble() < gap) spaces[r.nextInt(spaces.size)] else ""

    fun hexCase(h: String) = if (esc == Esc.ALL && r.nextBoolean()) h.uppercase() else h

    companion object {
        val JSON_SPACE = listOf(" ", "\t", "\r", "  ", " \t ")
        val JSON_SPACE_NL = JSON_SPACE + listOf("\n", "\r\n", " \n ")

        /** Not JSON white space: each makes a text damage wherever it sits outside a string. */
        val OTHER_SPACE = listOf("\u00a0", "\u000b", "\u000c", "\u2028", "\u0085", "\u3000", "\ufeff", "\u0000")
    }
}

object JsonText {
    fun write(j: J, st: Style): String = st.ws() + body(j, st) + st.ws()

    private fun body(j: J, st: Style): String = when (j) {
        is JStr -> str(j.s, st)
        is JNum -> j.raw
        is JBool -> j.b.toString()
        JNull -> "null"
        is JRaw -> j.text
        is JArr -> j.xs.joinToString(",", "[", "]") { write(it, st) }
        is JObj -> j.fields.joinToString(",", "{", "}") { f -> st.ws() + (f.rawKey ?: str(f.key, st)) + st.ws() + ":" + write(f.value, st) }
    }

    fun str(s: String, st: Style): String {
        val out = StringBuilder("\"")
        var prev = ' '
        for (c in s) {
            val u = "\\u" + st.hexCase("%04x".format(c.code))
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                st.esc == Esc.ALL && !(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == ' ') -> out.append(u)
                st.esc == Esc.ANDROID && c == '/' -> out.append("\\/")
                st.esc == Esc.JVM && c == '/' && prev == '<' -> out.append("\\/")
                st.esc != Esc.MINIMAL && c in "\b\t\n\u000c\r" -> out.append(mapOf('\b' to "\\b", '\t' to "\\t", '\n' to "\\n", '\u000c' to "\\f", '\r' to "\\r").getValue(c))
                st.esc == Esc.JVM && (c in '\u0080'..'\u009f' || c in '\u2000'..'\u20ff') -> out.append(u)
                c < ' ' -> out.append(u)
                else -> out.append(c)
            }
            prev = c
        }
        return out.append('"').toString()
    }
}

/** Seeded pieces: text that is valid Unicode (whole code points), numbers, keys and nested values. */
class Pieces(val r: Random) {
    fun <T> pick(xs: List<T>): T = xs[r.nextInt(xs.size)]

    fun chance(p: Double) = r.nextDouble() < p

    private val bits = listOf(
        "a", "IMG_", "2024", ".jpg", ".mp4", " ", "  ", "\t", "\"", "\\", "/", "</", "\u0000", "\u0001", "\u001f", "\u007f", "\u0080", "\u0085", "\u009f",
        "\u00a0", "\u00e9", "e\u0301", "\u2028", "\u2029", "\u2000", "\u20ac", "\ufeff", "\ufffe", "\uffff", "\u65e5\u672c", "\ud83d\ude00", "\ud800\udc00",
        "\udbff\udfff", "{", "}", "[", "]", ":", ",", "'", "\r", "\n", "%", "#", "?", "&", "=", "\u017f", "\u0130", "null", "true", "\\u0041",
    )

    fun text(maxBits: Int = 8): String = buildString { repeat(r.nextInt(maxBits + 1)) { append(pick(bits)) } }

    /** Mostly short, sometimes long (a cut name), rarely very long. */
    fun name(): String = when {
        chance(0.01) -> "N".repeat(70_000)
        chance(0.04) -> text(2).repeat(1 + r.nextInt(400)).take(3000)
        else -> text()
    }

    fun hex(bytes: Int): String = (1..bytes).joinToString("") { "%02x".format(r.nextInt(256)) }

    fun bytes(n: Int): ByteArray = ByteArray(n).also(r::nextBytes)

    val longs = listOf(0L, 1L, -1L, 1_700_000_000_000L, Long.MAX_VALUE, Long.MIN_VALUE, 9_007_199_254_740_993L, Int.MAX_VALUE + 1L, Int.MIN_VALUE - 1L)

    fun long(): Long = if (chance(0.3)) pick(longs) else if (r.nextBoolean()) r.nextLong(0, 4_000_000_000_000L) else r.nextLong()

    fun size(): Long = if (chance(0.2)) pick(listOf(0L, 1L, Long.MAX_VALUE, 1L shl 53, (1L shl 32) + 7)) else r.nextLong(0, 1L shl 40)

    fun int(): Int = if (chance(0.2)) pick(listOf(0, 1, -1, Int.MAX_VALUE, Int.MIN_VALUE)) else r.nextInt(-10, 10_000)

    /** Numbers that are not plain whole numbers in a `Long`, and texts that are not numbers at all. */
    val oddNumbers = listOf(
        "-0", "0.0", "-0.0", "1e2", "1E2", "1e+2", "1.0", "5.5", "2147483648", "-2147483649", "4294967296", "9223372036854775807", "9223372036854775808",
        "-9223372036854775808", "-9223372036854775809", "18446744073709551616", "1e400", "-1e400", "1e-400", "00", "01", "+1", ".5", "5.", "0x10", "Infinity",
        "NaN", "-", "1e", "1.e2", "--1", "1_000", "\u0661",
    )

    val keys = listOf("x", "zz", "V", "ID", "n ", "\u00e9", "", "id2", "seg", "rb2", "u", "k", "\ud83d\ude00", "v ", "S")

    /** Any value, nested up to [depth] more levels. */
    fun value(depth: Int): J = when (if (depth <= 0) r.nextInt(5) else r.nextInt(7)) {
        0 -> JStr(text())
        1 -> JNum(if (chance(0.3)) pick(oddNumbers.take(18)) else long().toString())
        2 -> JBool(r.nextBoolean())
        3 -> JNull
        4 -> JNum(r.nextInt(1000).toString())
        5 -> JArr(List(r.nextInt(4)) { value(depth - 1) })
        else -> JObj(List(r.nextInt(4)) { Field(pick(keys) + it, value(depth - 1)) })
    }

    /** A value nested exactly [levels] containers deep (1: an empty array). */
    fun nested(levels: Int): J = if (levels <= 1) (if (r.nextBoolean()) JArr(emptyList()) else JObj(emptyList())) else if (r.nextBoolean()) JArr(listOf(nested(levels - 1))) else JObj(listOf(Field("d", nested(levels - 1))))

    /** Escapes a string field may be given as written text, inside its quotes. */
    val oddEscapes = listOf(
        "\\ud800", "\\udc00", "\\udc00\\ud800", "\\ud83d\\ude00", "\\uD83D\\uDE00", "\\ud83dx", "\\ud83d\\u0041", "\\u00e9", "\\u00E9", "\\U00e9", "\\x41", "\\u12", "\\u12g4",
        "\\/", "\\'", "\\0", "\\u0000", "\\b\\f\\n\\r\\t", "\\a", "\\", "\\u2028", "\\uFEFF", "\\uffff",
    )

    /** Raw characters inside a string's quotes: control characters are not JSON there, the rest are. */
    val rawInString = listOf("\u0000", "\t", "\n", "\r", "\u001f", "\u007f", "\u0085", "\u2028", "\u00a0", "\ufeff")
}

/** Text-level and byte-level damage, each with its tag. */
object Damage {
    fun text(s: String, p: Pieces): Pair<String, String> = when (p.r.nextInt(9)) {
        0 -> "\ufeff$s" to "bom"
        1 -> s + p.pick(listOf("x", "{}", ",", "\u00a0", "\u0000", "//c", "/*c*/", "]", "\"")) to "trailing"
        2 -> p.pick(Style.OTHER_SPACE + listOf("x", ",", "//c\n")) + s to "leading"
        3 -> cut(s, p) to "cut"
        4 -> "[$s]" to "array"
        5 -> s.replaceFirst(",", ";") to "semicolon"
        6 -> s.replaceFirst("\":", "\"=>") to "arrow"
        7 -> insertOutside(s, p.pick(Style.OTHER_SPACE), p) to "otherspace"
        else -> s.replaceFirst("\"", "'").replaceFirst("\"", "'") to "singlequote"
    }

    /** [s] cut at a code point boundary. */
    fun cut(s: String, p: Pieces): String {
        if (s.isEmpty()) return s
        var at = p.r.nextInt(s.length)
        if (at > 0 && Character.isLowSurrogate(s[at]) && Character.isHighSurrogate(s[at - 1])) at--
        return s.substring(0, at)
    }

    /** [x] put right after a `,` or `:` outside strings (or at the end when there is none). */
    private fun insertOutside(s: String, x: String, p: Pieces): String {
        val spots = ArrayList<Int>()
        var inStr = false
        var esc = false
        for ((i, c) in s.withIndex()) {
            if (inStr) {
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
            } else if (c == '"') inStr = true else if (c == ',' || c == ':') spots += i + 1
        }
        val at = if (spots.isEmpty()) s.length else p.pick(spots)
        return s.substring(0, at) + x + s.substring(at)
    }

    val badUtf8 = listOf(
        byteArrayOf(0x80.toByte()), byteArrayOf(0xC0.toByte(), 0x80.toByte()), byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
        byteArrayOf(0xE2.toByte(), 0x82.toByte()), byteArrayOf(0xF5.toByte()), byteArrayOf(0xFF.toByte()), byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()),
        byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte()), byteArrayOf(0xC2.toByte()), byteArrayOf(0xE0.toByte(), 0x80.toByte(), 0x80.toByte()),
    )

    fun bytes(b: ByteArray, p: Pieces): Pair<ByteArray, String> {
        val at = if (b.isEmpty()) 0 else p.r.nextInt(b.size + 1)
        return when (p.r.nextInt(4)) {
            0 -> b.copyOfRange(0, at) + p.pick(badUtf8) + b.copyOfRange(at, b.size) to "badutf8"
            1 -> b.copyOf(at) to "cutbytes"
            2 -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + b to "bombytes"
            else -> b.copyOf().also { if (it.isNotEmpty()) it[p.r.nextInt(it.size)] = p.r.nextInt(256).toByte() } to "flipbyte"
        }
    }
}

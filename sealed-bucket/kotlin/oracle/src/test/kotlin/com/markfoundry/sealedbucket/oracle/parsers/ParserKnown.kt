package com.markfoundry.sealedbucket.oracle.parsers

import com.markfoundry.sealedbucket.oracle.net.ShareAddress
import java.util.Base64
import org.json.JSONObject

/**
 * The classes of difference the report explains (tmp/report-p1.md); a difference in none of them fails the run. Each is told by what the
 * input holds AND by which reader says what, so a class cannot swallow a difference of another direction.
 */
object ParserKnown {
    class Known(val id: String, val parsers: Set<String>, val why: String, val matches: (Case, String, String, String?) -> Boolean)

    private val json = setOf("json", "line", "segment", "manifest")
    private fun refused(v: String?) = v != null && v.substringBefore(' ') in setOf("D", "U", "F", "X")

    val all: List<Known> = listOf(
        Known("C1 lone surrogate escape", json, "Rust refuses a \\uD800-\\uDFFF escape that is not half of a pair; StrictJson and org.json (both) keep it") { c, j, a, r ->
            r != null && r != a && linesOf(c).any(::hasLoneSurrogateEscape) && (refused(r) || c.what == "segment")
        },
        Known("C2 minus zero on the JVM", setOf("line", "segment", "manifest"), "the JVM's org.json 20240303 stores -0 as a Double (damage); Android's stores 0, as Rust") { c, j, a, r ->
            j != a && (r == null || r == a) && linesOf(c).any(::hasMinusZero)
        },
        Known("C3 infinite number on Android", setOf("line", "segment", "manifest"), "Android's JSONObject.put refuses a number that is infinite as a double (1e400) anywhere in an object; the JVM jar and Rust keep it") { c, j, a, r ->
            a != j && (r == null || r == j) && linesOf(c).any(::hasInfiniteNumber)
        },
        Known("C4 address over 4,096 bytes", setOf("link"), "Rust (and the JS viewer) cap a link's address at 4,096 bytes and its fragment at 8,192; Kotlin has no cap") { c, j, a, r ->
            j == a && j.startsWith("L") && r == "X" && overCap(c)
        },
        // Fixed in Rust for stage 1b: what java.net.URI refuses, Rust refuses too (an address Kotlin refuses and Rust takes is unexplained). What is left
        // is the other way: java.net.URI takes three forms RFC 3986 and a server's host rule do not, and no presigner writes one.
        Known("C5 address only java.net.URI takes", setOf("url", "link", "manifest"), "Rust's check is RFC 3986 characters and a server host (a DNS name or dotted IPv4); java.net.URI also takes a bracketed IPv6 host, characters outside ASCII and a bracket in the query, which no presigner writes") { c, j, a, r ->
            j == a && !refused(j) && r != null && refused(r) && addressesOf(c).any { (u, name) -> ShareAddress.isObjectUrl(u, name) && !rustIsObjectUrl(u, name) && onlyUriTakes(u) }
        },
        Known("C6 unknown expected kind", setOf("header"), "a kind outside 1 to 5 asked by the caller: Kotlin throws IllegalArgumentException, Rust says damaged") { c, j, a, r ->
            c.args[0].toInt() !in 1..5 && j == "XI" && a == "XI" && r == "X"
        },
    )

    fun classOf(parser: String, c: Case, j: String, a: String, r: String?): Known? = all.firstOrNull { parser in it.parsers && it.matches(c, j, a, r) }

    /** The JSON texts a case holds: the whole input, and for a segment each of its lines as the readers split them. */
    private fun linesOf(c: Case): List<String> {
        val text = com.markfoundry.sealedbucket.oracle.diff.GcbHost.strictUtf8(c.input) ?: return emptyList()
        return if (c.what == "segment") text.split('\n') else listOf(text)
    }

    /** Escapes `\uXXXX` read as the readers read them (`\\` is a backslash, not the start of an escape): a high half not followed by a low one, or a low one alone. */
    fun hasLoneSurrogateEscape(s: String): Boolean {
        var i = 0
        var pendingHigh = false
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                if (s[i + 1] == 'u' && i + 6 <= s.length) {
                    val v = s.substring(i + 2, i + 6).toIntOrNull(16)
                    if (v != null) {
                        val high = v in 0xD800..0xDBFF
                        val low = v in 0xDC00..0xDFFF
                        if (pendingHigh && !low) return true
                        if (low && !pendingHigh) return true
                        pendingHigh = high
                        i += 6
                        continue
                    }
                }
                if (pendingHigh) return true
                i += 2
                continue
            }
            if (pendingHigh) return true
            i++
        }
        return pendingHigh
    }

    /** Number tokens outside strings. */
    private fun numbers(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        var inStr = false
        while (i < s.length) {
            val ch = s[i]
            if (inStr) {
                if (ch == '\\') i++ else if (ch == '"') inStr = false
                i++
                continue
            }
            if (ch == '"') {
                inStr = true
                i++
                continue
            }
            if (ch == '-' || ch in '0'..'9') {
                val start = i
                while (i < s.length && (s[i] in '0'..'9' || s[i] in "+-.eE")) i++
                out += s.substring(start, i)
                continue
            }
            i++
        }
        return out
    }

    fun hasMinusZero(s: String) = numbers(s).any { it == "-0" }

    fun hasInfiniteNumber(s: String) = numbers(s).any { n -> n.toDoubleOrNull()?.isInfinite() == true }

    private fun overCap(c: Case): Boolean {
        val fragment = c.kotlinText?.substringAfter("/#") ?: return false
        val parts = fragment.split('.')
        val address = parts.getOrNull(3)?.let { runCatching { Base64.getUrlDecoder().decode(it) }.getOrNull() } ?: return false
        return address.size > 4096 || fragment.length > 8192
    }

    /** The addresses a case asks to be checked, with the name each must end with. */
    private fun addressesOf(c: Case): List<Pair<String, String>> = when (c.what) {
        "url" -> listOf(String(c.input, Charsets.UTF_8) to c.args[0])
        "link" -> {
            val parts = c.kotlinText!!.substringAfter("/#").split('.')
            val raw = parts.getOrNull(3)?.let { runCatching { Base64.getUrlDecoder().decode(it) }.getOrNull() }
            if (raw == null || parts.size < 3) emptyList() else listOf(String(raw, Charsets.UTF_8) to "s/${parts[2]}")
        }
        // The item addresses with their escapes read (`\/` and the like): org.json is lenient enough for a manifest that is damage elsewhere.
        else -> runCatching {
            val items = JSONObject(String(c.input, Charsets.UTF_8)).getJSONArray("i")
            (0 until items.length()).flatMap { n ->
                val item = items.optJSONObject(n)
                val id = item?.opt("id") as? String
                val u = item?.optJSONObject("u")
                if (id == null || u == null) emptyList() else listOfNotNull((u.opt("o") as? String)?.let { it to "o/$id" }, (u.opt("th") as? String)?.let { it to "t/$id" })
            }
        }.getOrDefault(emptyList())
    }

    /** The three forms of class C5: a bracketed host, a character outside ASCII, a bracket in the query. */
    fun onlyUriTakes(url: String): Boolean = url.removePrefix("https://").startsWith("[") || url.any { it.code > 0x7e } || url.substringAfter('?', "").any { it == '[' || it == ']' }

    /** rust/core/src/share.rs is_object_url, line for line (the url corpus checks this copy against the real one). */
    fun rustIsObjectUrl(url: String, name: String): Boolean {
        if (!url.startsWith("https://")) return false
        val rest = url.removePrefix("https://")
        if (!isRfc3986(rest)) return false
        val end = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, end)
        val path = rest.substring(end).substringBefore('?')
        return isServer(authority) && path.endsWith(name) && path.removeSuffix(name).endsWith("/")
    }

    private fun hex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun isRfc3986(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%') {
                if (i + 2 >= text.length || !hex(text[i + 1]) || !hex(text[i + 2])) return false
                i += 3
            } else if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~!$&'()*+,;=:@/?") {
                i++
            } else {
                return false
            }
        }
        return true
    }

    private fun isServer(authority: String): Boolean {
        val host = authority.substringBefore(':')
        val port = if (':' in authority) authority.substringAfter(':') else ""
        val portOk = port.all { it in '0'..'9' } && (port.isEmpty() || port.toIntOrNull() != null)
        return portOk && (isIpv4(host) || isDnsName(host))
    }

    private fun isIpv4(host: String): Boolean {
        val parts = host.split('.')
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it in '0'..'9' } && (p.toLongOrNull()?.let { it <= 255 } ?: false) }
    }

    private fun isDnsName(host: String): Boolean {
        val labels = host.removeSuffix(".").split('.')
        fun alnum(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
        val label = { l: String -> l.isNotEmpty() && alnum(l.first()) && alnum(l.last()) && l.all { alnum(it) || it == '-' } }
        val lastOk = labels.size == 1 || labels.last().firstOrNull()?.let { it in 'a'..'z' || it in 'A'..'Z' } == true
        return labels.all(label) && lastOk
    }
}

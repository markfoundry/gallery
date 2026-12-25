package com.markfoundry.gallery.domain

import java.text.Normalizer

/**
 * Text folded for searching: lower case, no accents, full-width and ligature characters made plain (NFKD), every run of
 * whitespace one space, the ends trimmed. Each folded character remembers the characters of the original it came from
 * ([start], [end]), so a match can be shown in the original spelling.
 */
class Normalized(val text: String, val start: IntArray, val end: IntArray)

object TextNorm {
    fun fold(raw: String): String = normalize(raw).text

    fun normalize(raw: String): Normalized {
        val out = StringBuilder(raw.length)
        var starts = IntArray(raw.length + 8)
        var ends = IntArray(raw.length + 8)
        var n = 0
        fun add(unit: Char, from: Int, to: Int) {
            if (n == starts.size) {
                starts = starts.copyOf(n * 2)
                ends = ends.copyOf(n * 2)
            }
            out.append(unit)
            starts[n] = from
            ends[n] = to
            n++
        }
        fun space(from: Int, to: Int) {
            if (n > 0 && out[n - 1] != ' ') add(' ', from, to)
        }
        fun put(cp: Int, from: Int, to: Int) {
            for (unit in Character.toChars(Character.toLowerCase(cp))) add(unit, from, to)
        }
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val from = i
            i += Character.charCount(cp)
            when {
                cp < 0x80 -> if (Character.isWhitespace(cp)) space(from, i) else put(cp, from, i)
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> space(from, i)
                cp == SHARP_S -> {
                    add('s', from, i)
                    add('s', from, i)
                }
                else -> {
                    val decomposed = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFKD)
                    var j = 0
                    while (j < decomposed.length) {
                        val d = decomposed.codePointAt(j)
                        j += Character.charCount(d)
                        when {
                            isMark(d) -> Unit
                            Character.isWhitespace(d) || Character.isSpaceChar(d) -> space(from, i)
                            else -> put(d, from, i)
                        }
                    }
                }
            }
        }
        if (n > 0 && out[n - 1] == ' ') {
            out.setLength(n - 1)
            n--
        }
        return Normalized(out.toString(), starts.copyOf(n), ends.copyOf(n))
    }

    private const val SHARP_S = 0xDF

    private fun isMark(cp: Int): Boolean {
        val t = Character.getType(cp)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.ENCLOSING_MARK.toInt()
    }
}

/** A search result's excerpt of the original text, with the parts that matched as inclusive ranges of [text]. */
data class Snippet(val text: String, val highlights: List<IntRange>)

/**
 * Searching the text found in photos (Live Text). A query is folded and split into words; a photo matches when every word
 * is there. A word matches at the start of a word (typing "pass" finds "password"); a word that starts with Chinese or
 * Japanese script matches anywhere, because those scripts have no spaces. PP-OCRv4 also drops the spaces of small English
 * print ("Thankyouforyourbusiness"), so a word of three letters or more is found inside a word too, ranked below the ones
 * that start a word. Case, accents and full-width forms do not matter.
 */
object TextSearch {
    /** At most this many words of a query are used. */
    const val MAX_TOKENS = 8

    /** A better match has a higher [rank]: whole words first, then words that start a word, then an earlier position. */
    class Match(val firstPos: Int, val exactWords: Int, val startWords: Int) {
        val rank: Int get() = exactWords * RANK_WORD + startWords * RANK_START - firstPos
    }

    /** The folded words of [query]; empty when there is nothing worth searching (no word, or only single Latin letters and symbols). */
    fun tokens(query: String): List<String> {
        val words = TextNorm.fold(query).split(' ').filter { w -> w.any { it.isLetterOrDigit() } }.distinct().take(MAX_TOKENS)
        val useful = words.any { it.length >= 2 || startsUnspaced(it) }
        return if (useful) words else emptyList()
    }

    /** How [norm] (already folded) matches every one of [tokens], or null when a word is missing. */
    fun match(norm: String, tokens: List<String>): Match? {
        if (tokens.isEmpty()) return null
        var first = Int.MAX_VALUE
        var exactWords = 0
        var startWords = 0
        for (token in tokens) {
            val unspaced = startsUnspaced(token)
            var from = 0
            var found = -1
            var inside = -1
            var exact = false
            while (true) {
                val p = norm.indexOf(token, from)
                if (p < 0) break
                if (unspaced || p == 0 || !isWordChar(norm[p - 1])) {
                    if (found < 0) found = p
                    val end = p + token.length
                    if (unspaced || end == norm.length || !isWordChar(norm[end])) {
                        exact = true
                        break
                    }
                } else if (inside < 0) {
                    inside = p
                }
                from = p + 1
            }
            val at = when {
                found >= 0 -> found
                inside >= 0 && token.length >= MIN_INSIDE -> inside
                else -> return null
            }
            if (at < first) first = at
            if (found >= 0) startWords++
            if (exact) exactWords++
        }
        return Match(first, exactWords, startWords)
    }

    /**
     * An excerpt of [raw] about [maxChars] long around the first match, with "…" where it is cut, line breaks as spaces,
     * and every match inside it marked. Null when [raw] does not match all of [tokens].
     */
    fun snippet(raw: String, tokens: List<String>, maxChars: Int = SNIPPET_CHARS): Snippet? {
        val n = TextNorm.normalize(raw)
        if (match(n.text, tokens) == null) return null
        // Every valid occurrence, as ranges of the original.
        val spans = ArrayList<IntRange>()
        for (token in tokens) {
            val unspaced = startsUnspaced(token)
            var from = 0
            while (spans.size < MAX_MARKS) {
                val p = n.text.indexOf(token, from)
                if (p < 0) break
                if (unspaced || p == 0 || !isWordChar(n.text[p - 1]) || token.length >= MIN_INSIDE) spans += n.start[p] until n.end[p + token.length - 1]
                from = p + 1
            }
        }
        if (spans.isEmpty()) return null
        spans.sortBy { it.first }
        val lead = spans.first()
        val room = (maxChars - (lead.last - lead.first + 1)).coerceAtLeast(0)
        val wStart = (lead.first - room / 2).coerceAtLeast(0)
        val wEnd = (wStart + maxChars).coerceAtMost(raw.length)
        val prefix = if (wStart > 0) "…" else ""
        val suffix = if (wEnd < raw.length) "…" else ""
        val body = raw.substring(wStart, wEnd).map { if (it == '\n' || it == '\r' || it == '\t') ' ' else it }.joinToString("")
        val marks = spans.filter { it.first >= wStart && it.last < wEnd }
            .map { (it.first - wStart + prefix.length)..(it.last - wStart + prefix.length) }
        return Snippet(prefix + body + suffix, marks)
    }

    private const val RANK_WORD = 1_000_000
    private const val RANK_START = 100_000

    /** A word shorter than this must start a word: "no" would be inside "know" and "casino". */
    private const val MIN_INSIDE = 3
    private const val SNIPPET_CHARS = 90
    private const val MAX_MARKS = 40

    private fun startsUnspaced(token: String): Boolean = token.isNotEmpty() && unspaced(token.codePointAt(0))

    private fun unspaced(cp: Int): Boolean = when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
        else -> false
    }

    /** A letter or digit of a script with spaces: what a word is made of. */
    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() && !unspaced(c.code)
}

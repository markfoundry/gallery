package com.markfoundry.gallery.ml.smart

import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject

/** One encoded text: [ids] always [ClipTokenizer.CONTEXT] long (padded), of which the first [length] are real. */
class ClipTokens(val ids: LongArray, val length: Int, val truncated: Boolean)

/**
 * OpenAI CLIP's byte-level BPE tokenizer (the one ViT-B/32 was trained with), in plain Kotlin:
 * 1. clean: NFC, control characters dropped, every run of Unicode white space to one space, trimmed, lower-cased
 *    (OpenAI runs ftfy and html.unescape first; neither matters for typed queries: ASSUMED, docs/SMART-SEARCH.md);
 * 2. split with CLIP's regex: contractions, runs of letters, single digits, runs of anything else;
 * 3. each piece's UTF-8 bytes become GPT-2's printable byte characters ([byteChars]), so any text encodes and there is
 *    no unknown token;
 * 4. BPE merges by rank, with `</w>` on the last symbol of each piece;
 * 5. start token, at most [MAX_CONTENT] tokens, end token, padded to [CONTEXT] with [PAD].
 * The special-token text `<|startoftext|>` typed by someone is ordinary text here (it cannot end a query early).
 */
class ClipTokenizer(private val vocab: Map<String, Int>, merges: List<Pair<String, String>>) {
    private val ranks: HashMap<String, Int> = HashMap<String, Int>(merges.size * 2).also { m ->
        merges.forEachIndexed { i, (a, b) -> m["$a $b"] = i }
    }
    private val byId: Array<String?> by lazy {
        arrayOfNulls<String>((vocab.values.maxOrNull() ?: -1) + 1).also { a -> vocab.forEach { (k, v) -> a[v] = k } }
    }
    private val byteOf: Map<Char, Int> by lazy { BYTE_CHARS.withIndex().associate { (b, c) -> c to b } }

    val vocabSize: Int get() = vocab.size
    val mergeCount: Int get() = ranks.size

    fun vocabId(token: String): Int? = vocab[token]

    fun encode(text: String): ClipTokens {
        val out = ArrayList<Int>()
        for (word in words(clean(text))) {
            for (piece in bpe(byteText(word))) {
                // Every byte character and its `</w>` form is in the vocabulary, so a merge result always is too.
                out += vocab[piece] ?: error("ClipTokenizer.encode: $piece is not in the vocabulary")
            }
            if (out.size > MAX_CONTENT) break
        }
        val truncated = out.size > MAX_CONTENT
        val content = if (truncated) out.subList(0, MAX_CONTENT) else out
        val ids = LongArray(CONTEXT) { PAD.toLong() }
        ids[0] = BOS.toLong()
        content.forEachIndexed { i, id -> ids[i + 1] = id.toLong() }
        ids[content.size + 1] = EOS.toLong()
        return ClipTokens(ids, content.size + 2, truncated)
    }

    /**
     * Whether [text] has a word of two or more letters that the vocabulary holds whole ("bike", "juice"). Typed
     * gibberish ("qwzx vbnm") only exists in pieces; [SmartTuning.FLOOR_UNKNOWN_WORDS] holds such a query to more.
     */
    fun knowsAWord(text: String): Boolean = words(clean(text)).any { w ->
        w.length > 1 && w.all { it.isLetter() } && vocab.containsKey(byteText(w) + END_OF_WORD)
    }

    /** [word]'s UTF-8 bytes as GPT-2's byte characters, the alphabet BPE and the vocabulary use. */
    private fun byteText(word: String): String {
        val utf8 = word.toByteArray(Charsets.UTF_8)
        return String(CharArray(utf8.size) { BYTE_CHARS[utf8[it].toInt() and 0xFF] })
    }

    /** The text back from [tokens] (for tests): each `</w>` becomes a space. */
    fun decode(tokens: ClipTokens): String {
        val sb = StringBuilder()
        for (i in 1 until tokens.length - 1) sb.append(byId[tokens.ids[i].toInt()] ?: "")
        val text = sb.toString().replace(END_OF_WORD, " ")
        val bytes = ArrayList<Byte>(text.length)
        for (c in text) bytes += if (c == ' ') 0x20 else (byteOf[c] ?: '?'.code).toByte()
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /** GPT-2's BPE over one piece (already in byte characters). */
    private fun bpe(token: String): List<String> {
        if (token.isEmpty()) return emptyList()
        var word: MutableList<String> = ArrayList(token.length)
        for (i in 0 until token.length - 1) word += token[i].toString()
        word += token.last() + END_OF_WORD
        while (word.size > 1) {
            var best = -1
            var bestRank = Int.MAX_VALUE
            for (i in 0 until word.size - 1) {
                val r = ranks["${word[i]} ${word[i + 1]}"] ?: continue
                if (r < bestRank) {
                    bestRank = r
                    best = i
                }
            }
            if (best < 0) break
            val first = word[best]
            val second = word[best + 1]
            // Merge every occurrence of the pair, left to right, as the reference does.
            val next = ArrayList<String>(word.size)
            var i = 0
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == first && word[i + 1] == second) {
                    next += first + second
                    i += 2
                } else {
                    next += word[i]
                    i++
                }
            }
            word = next
        }
        return word
    }

    companion object {
        const val CONTEXT = 77
        const val MAX_CONTENT = CONTEXT - 2
        const val BOS = 49406
        const val EOS = 49407

        /** Hugging Face's pad token for CLIP is the end token; the text model pools at the FIRST highest id, the real end. */
        const val PAD = EOS
        private const val END_OF_WORD = "</w>"

        /** CLIP's split, without the two special-token alternatives (typed text never becomes a special token). */
        private val PATTERN = Regex("""'s|'t|'re|'ve|'m|'ll|'d|\p{L}+|\p{N}|[^\s\p{L}\p{N}]+""")

        private val BYTE_CHARS: CharArray = run {
            val bs = ArrayList<Int>()
            bs += '!'.code..'~'.code
            bs += 0xA1..0xAC
            bs += 0xAE..0xFF
            val cs = ArrayList(bs)
            var n = 0
            for (b in 0 until 256) {
                if (b !in bs) {
                    bs += b
                    cs += 256 + n
                    n++
                }
            }
            val table = CharArray(256)
            for (i in bs.indices) table[bs[i]] = cs[i].toChar()
            table
        }

        /** GPT-2's `bytes_to_unicode`: byte value to the printable character BPE works on. */
        fun byteChars(): CharArray = BYTE_CHARS.copyOf()

        fun clean(text: String): String {
            val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
            // Android's ICU regex has no (?U) flag, so whitespace runs (Unicode, like Python's \s) are folded by hand.
            val sb = StringBuilder(nfc.length)
            var space = false
            for (c in nfc) {
                if (c.isWhitespace() || c == '\u0085') {
                    space = sb.isNotEmpty()
                    continue
                }
                if (Character.getType(c) == Character.CONTROL.toInt()) continue
                if (space) sb.append(' ')
                space = false
                sb.append(c)
            }
            return sb.toString().lowercase(Locale.ROOT)
        }

        /** The pieces CLIP's regex makes of already [clean]ed text. */
        fun words(cleaned: String): List<String> = PATTERN.findAll(cleaned).map { it.value }.toList()

        /** Reads `vocab.json` (token to id) and `merges.txt` (a `#version` line, then one "a b" rule per line). */
        fun load(vocabJson: String, mergesText: String): ClipTokenizer {
            val o = JSONObject(vocabJson)
            val vocab = HashMap<String, Int>(o.length() * 2)
            for (k in o.keys()) vocab[k] = o.getInt(k)
            val merges = mergesText.lineSequence()
                .drop(1)
                .filter { it.isNotBlank() }
                .take(MERGES)
                .map { line ->
                    val sp = line.indexOf(' ')
                    require(sp > 0) { "ClipTokenizer.load: bad merge line" }
                    line.substring(0, sp) to line.substring(sp + 1)
                }
                .toList()
            return ClipTokenizer(vocab, merges)
        }

        /** 49152 - 256 - 2: the merges the reference reads (`merges[1:49152-256-2+1]`). */
        private const val MERGES = 48894
    }
}

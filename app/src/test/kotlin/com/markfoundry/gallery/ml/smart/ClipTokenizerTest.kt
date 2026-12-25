package com.markfoundry.gallery.ml.smart

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The CLIP BPE tokenizer. Two kinds of cases:
 * - a tiny hand-made vocabulary and merge list, so the BPE rules themselves (merge order, `</w>`, byte fallback,
 *   truncation, padding) are checked on every run;
 * - the real `vocab.json` and `merges.txt` (never in the repository): set `SMART_SEARCH_MODELS` to the folder that
 *   holds them, otherwise these cases are skipped. Each says where its expected ids come from:
 *   VERIFIED = given with the task as the reference output, and every id checked in vocab.json;
 *   VOCAB = every id looked up in vocab.json by hand, the split follows the CLIP regex (one regex match = one word);
 *   ASSUMED = from memory of OpenAI's `clip.tokenize`, not run against the reference tokenizer here.
 */
class ClipTokenizerTest {
    // A byte-level alphabet with no merges at all, plus a few merges for "cat" and "ca".
    private fun tiny(): ClipTokenizer {
        val vocab = HashMap<String, Int>()
        val chars = ClipTokenizer.byteChars()
        chars.forEachIndexed { i, c -> vocab[c.toString()] = i }
        chars.forEachIndexed { i, c -> vocab["$c</w>"] = 256 + i }
        val merges = listOf("c a", "ca t</w>", "ca t")
        var next = 512
        for (m in merges) vocab[m.replace(" ", "")] = next++
        vocab["<|startoftext|>"] = ClipTokenizer.BOS
        vocab["<|endoftext|>"] = ClipTokenizer.EOS
        return ClipTokenizer(vocab, merges.map { it.substringBefore(' ') to it.substringAfter(' ') })
    }

    private fun ids(t: ClipTokenizer, text: String): List<Long> {
        val enc = t.encode(text)
        return enc.ids.take(enc.length).toList()
    }

    @Test
    fun theBytesToUnicodeTableIsGpt2s() {
        val chars = ClipTokenizer.byteChars()
        assertEquals(256, chars.size)
        assertEquals(256, chars.toSet().size)
        // Printable bytes map to themselves; the space is moved to U+0120 ('Ġ'), as in GPT-2.
        assertEquals('!', chars['!'.code])
        assertEquals('~', chars['~'.code])
        assertEquals('Ġ', chars[' '.code])
        assertEquals('Ā', chars[0])
    }

    @Test
    fun mergesApplyByRankAndTheLastSymbolCarriesTheEndOfWord() {
        val t = tiny()
        // "cat" -> c a t</w> -> ca t</w> -> cat</w> (rank 1 wins over nothing else).
        assertEquals(listOf(ClipTokenizer.BOS.toLong(), 513L, ClipTokenizer.EOS.toLong()), ids(t, "cat"))
        // "cats": c a t s</w> -> ca t s</w> -> cat s</w> ("ca t" is rank 2) -> no more merges.
        val s = t.vocabId("s</w>")!!.toLong()
        assertEquals(listOf(ClipTokenizer.BOS.toLong(), 514L, s, ClipTokenizer.EOS.toLong()), ids(t, "cats"))
    }

    @Test
    fun emptyAndBlankTextIsJustTheStartAndEndTokens() {
        val t = tiny()
        for (text in listOf("", "   ", "\n\t", "\u0000")) {
            val enc = t.encode(text)
            assertEquals(2, enc.length)
            assertEquals(ClipTokenizer.BOS.toLong(), enc.ids[0])
            assertEquals(ClipTokenizer.EOS.toLong(), enc.ids[1])
            assertFalse(enc.truncated)
        }
    }

    @Test
    fun everythingIsPaddedTo77WithTheEndToken() {
        val enc = tiny().encode("cat")
        assertEquals(77, enc.ids.size)
        assertTrue(enc.ids.drop(enc.length).all { it == ClipTokenizer.PAD.toLong() })
    }

    @Test
    fun longTextKeeps75TokensThenTheEndToken() {
        val enc = tiny().encode(List(100) { "cat" }.joinToString(" "))
        assertEquals(77, enc.length)
        assertTrue(enc.truncated)
        assertEquals(ClipTokenizer.BOS.toLong(), enc.ids[0])
        assertEquals(ClipTokenizer.EOS.toLong(), enc.ids[76])
        assertTrue(enc.ids.slice(1..75).all { it == 513L })
    }

    @Test
    fun anyUnicodeFallsBackToBytesAndDecodesBack() {
        val t = tiny()
        for (text in listOf("café", "自行车", "साइकिल", "🚲 bike", "naïve résumé")) {
            val enc = t.encode(text)
            assertTrue(text, enc.length > 2)
            assertTrue(text, enc.ids.take(enc.length).all { it in 0..ClipTokenizer.EOS })
            // Words are joined back with spaces (a Devanagari vowel sign is not a letter to the CLIP regex, so it splits).
            assertEquals(text, ClipTokenizer.clean(text).replace(" ", ""), t.decode(enc).replace(" ", ""))
        }
    }

    @Test
    fun cleaningLowersCollapsesSpacesAndDropsControlCharacters() {
        assertEquals("hello world!", ClipTokenizer.clean("  Hello \t\n  World!  "))
        assertEquals("ab", ClipTokenizer.clean("a\u0000b"))
        // NFC: an e and a combining acute become one character.
        assertEquals("café", ClipTokenizer.clean("café"))
        // Any Unicode space counts (no-break space), and CJK text stays one word, as in OpenAI's tokenizer and the
        // Hugging Face fast one (only the slow one without ftfy puts spaces around CJK characters).
        assertEquals("a b", ClipTokenizer.clean("a\u00a0\u2003b"))
        assertEquals("自行车", ClipTokenizer.clean("自行车"))
    }

    @Test
    fun theRegexSplitsDigitsOneByOneAndKeepsContractions() {
        assertEquals(listOf("2", "0", "2", "4"), ClipTokenizer.words("2024"))
        assertEquals(listOf("cat", "'s", "toy"), ClipTokenizer.words("cat's toy"))
        assertEquals(listOf("wow", "!!!"), ClipTokenizer.words("wow!!!"))
        assertEquals(listOf("a", ",", "b", "...", "c"), ClipTokenizer.words("a, b... c"))
    }

    @Test
    fun typedSpecialTokensAreOrdinaryText() {
        // A query cannot inject a start or end token: "<|endoftext|>" is punctuation and letters.
        val enc = tiny().encode("<|endoftext|>")
        val inside = enc.ids.slice(1 until enc.length - 1)
        assertTrue(inside.isNotEmpty())
        assertTrue(inside.none { it == ClipTokenizer.EOS.toLong() || it == ClipTokenizer.BOS.toLong() })
    }

    // --- The real vocabulary (skipped unless SMART_SEARCH_MODELS names its folder) ---

    private fun real(): ClipTokenizer {
        val dir = System.getenv("SMART_SEARCH_MODELS")?.let(::File)
        assumeTrue("set SMART_SEARCH_MODELS to the folder with vocab.json and merges.txt", dir != null && File(dir, "vocab.json").isFile)
        return Cache.tokenizer ?: ClipTokenizer.load(File(dir, "vocab.json").readText(), File(dir, "merges.txt").readText()).also { Cache.tokenizer = it }
    }

    private object Cache {
        var tokenizer: ClipTokenizer? = null
    }

    private fun assertTokens(expected: List<Long>, text: String) {
        assertEquals(text, listOf(49406L) + expected + 49407L, ids(real(), text))
    }

    @Test
    fun realVocabularyHasTheExpectedSize() {
        val t = real()
        assertEquals(49408, t.vocabSize)
        assertEquals(48894, t.mergeCount)
    }

    @Test
    fun verifiedReference() {
        // VERIFIED: the task's reference.
        assertTokens(listOf(320, 1125, 539, 320, 2368), "a photo of a cat")
    }

    @Test
    fun assumedReferencesFromTheClipReadme() {
        // ASSUMED: clip.tokenize(["a diagram", "a dog", "a cat"]) in OpenAI's README; ids also found in vocab.json.
        assertTokens(listOf(320, 22697), "a diagram")
        assertTokens(listOf(320, 1929), "a dog")
        assertTokens(listOf(320, 2368), "a cat")
    }

    @Test
    fun vocabCheckedCases() {
        // VOCAB: case, repeated spaces and trailing punctuation ("!</w>" = 256).
        assertTokens(listOf(3306, 1002, 256), "Hello   World!")
        // VOCAB: one token per digit ("2</w>" 273, "0</w>" 271, "4</w>" 275).
        assertTokens(listOf(273, 271, 273, 275), "2024")
        // VOCAB: contraction "'s" is its own word.
        assertTokens(listOf(2368, 568), "cat's")
        // VOCAB: a run of punctuation is one word ("!!!</w>" 995).
        assertTokens(listOf(2781, 995), "wow!!!")
        // VOCAB: the owner's words.
        assertTokens(listOf(6916), "juice")
        assertTokens(listOf(1677), "Christmas")
        assertTokens(listOf(3701), "bike")
        assertTokens(listOf(1615), "car")
        assertTokens(listOf(320, 1125, 539, 3701), "a photo of bike")
    }

    @Test
    fun realVocabularyRoundTripsUnicode() {
        val t = real()
        for (text in listOf("café au lait", "自行车", "साइकिल", "🚲🎄", "über straße")) {
            val enc = t.encode(text)
            assertEquals(text, ClipTokenizer.clean(text).replace(" ", ""), t.decode(enc).replace(" ", ""))
        }
    }

    @Test
    fun realVocabularyKnowsEverydayWordsButNotTypedGibberish() {
        val t = real()
        for (q in listOf("bike", "juice", "Christmas tree", "car", "a dog on the beach", "bikes", "dachshund", "qwzx bike")) assertTrue(q, t.knowsAWord(q))
        // The emulator's gibberish, and rare real words ("samosa") that only get the stricter floor, not nothing.
        for (q in listOf("qwzx vbnm", "blorp zint", "asdfgh", "samosa", "bycicle", "", "2024", "x y")) assertFalse(q, t.knowsAWord(q))
    }

    @Test
    fun realTruncationAndPadding() {
        val enc = real().encode(List(90) { "cat" }.joinToString(" "))
        assertEquals(77, enc.length)
        assertArrayEquals(LongArray(75) { 2368 }, enc.ids.copyOfRange(1, 76))
        assertEquals(49407L, enc.ids[76])
    }
}

package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ModelLoadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CtcDecodeTest {
    private val alphabet = CtcAlphabet.fromCharacters("a\nb\nc\n　")

    /** Logits [steps, classes] with probability [p] on the chosen class of each step and the rest shared out. */
    private fun probs(vararg picks: Int, p: Float = 0.9f, classes: Int = alphabet.size): FloatArray {
        val out = FloatArray(picks.size * classes) { (1f - p) / (classes - 1) }
        picks.forEachIndexed { t, c -> out[t * classes + c] = p }
        return out
    }

    @Test
    fun theAlphabetIsBlankThenTheDictionaryThenASpace() {
        assertEquals(listOf("blank", "a", "b", "c", "　", " "), alphabet.symbols)
        assertEquals(6, alphabet.size)
    }

    @Test
    fun repeatsAreMergedAndBlanksSeparateRealRepeats() {
        // a a blank a b b: "aab" (the blank lets the second a stand), as PaddleOCR's greedy CTC.
        val d = Ctc.decode(probs(1, 1, 0, 1, 2, 2), 0, 6, alphabet.size, alphabet)
        assertEquals("aab", d.text)
        assertEquals(0.9f, d.score, 1e-5f)
    }

    @Test
    fun blanksAloneGiveNoTextAndTheLastClassIsASpace() {
        val none = Ctc.decode(probs(0, 0, 0), 0, 3, alphabet.size, alphabet)
        assertEquals("", none.text)
        assertEquals(0f, none.score, 0f)
        val spaced = Ctc.decode(probs(1, 5, 2, 0, 4), 0, 5, alphabet.size, alphabet)
        assertEquals("a b　", spaced.text)
    }

    @Test
    fun theScoreIsTheMeanProbabilityOfTheKeptCharacters() {
        val classes = alphabet.size
        val p = FloatArray(4 * classes) { 0.01f }
        p[0 * classes + 1] = 0.9f // a, kept
        p[1 * classes + 1] = 0.99f // a again: dropped as a repeat, so it does not count
        p[2 * classes + 0] = 0.8f // blank
        p[3 * classes + 2] = 0.5f // b, kept
        val d = Ctc.decode(p, 0, 4, classes, alphabet)
        assertEquals("ab", d.text)
        assertEquals(0.7f, d.score, 1e-5f)
    }

    @Test
    fun decodesItemsOfABatchByOffset() {
        val first = probs(1, 2)
        val second = probs(3, 3)
        val all = first + second
        assertEquals("ab", Ctc.decode(all, 0, 2, alphabet.size, alphabet).text)
        assertEquals("c", Ctc.decode(all, 2 * alphabet.size, 2, alphabet.size, alphabet).text)
    }

    @Test
    fun aModelWithAnotherClassCountIsRefused() {
        try {
            Ctc.decode(probs(1, 2, classes = 4), 0, 2, 4, alphabet)
            fail("expected ModelLoadException")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!.contains("6"))
        }
    }

    @Test
    fun theDictionaryComesFromTheMetadataLineByLine() {
        val a = CtcAlphabet.fromCharacters("x\ny")
        assertEquals(listOf("blank", "x", "y", " "), a.symbols)
        // A trailing newline would add an empty symbol: it is not one.
        assertEquals(listOf("blank", "x", " "), CtcAlphabet.fromCharacters("x\n").symbols)
    }
}

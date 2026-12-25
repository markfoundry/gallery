package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ModelLoadException

/**
 * The recogniser's symbols: class 0 is the CTC blank, then the dictionary in file order, then a space (PaddleOCR adds it
 * after the dictionary: `use_space_char`). PP-OCRv4's model has 6,625 classes: blank + 6,623 characters + the space.
 */
class CtcAlphabet private constructor(val symbols: List<String>) {
    val size: Int get() = symbols.size

    companion object {
        /** From the model's `character` metadata: one symbol per line (a line can be a space-like character). */
        fun fromCharacters(character: String): CtcAlphabet {
            val chars = character.split('\n').let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
            return CtcAlphabet(listOf("blank") + chars + " ")
        }
    }
}

/** A decoded line and the mean probability of the characters kept. */
data class Decoded(val text: String, val score: Float)

object Ctc {
    /**
     * Greedy CTC decoding of one item of a batch ([steps] x [classes] probabilities starting at [offset]): the best class at
     * each step; a repeat of the previous step's class and the blank are dropped; the rest are the text. The score is the
     * mean of the kept characters' probabilities, 0 for no text (PaddleOCR's `CTCLabelDecode`).
     */
    fun decode(probs: FloatArray, offset: Int, steps: Int, classes: Int, alphabet: CtcAlphabet): Decoded {
        if (classes != alphabet.size) throw ModelLoadException("OCR: the recognizer has $classes classes but its dictionary has ${alphabet.size}")
        val text = StringBuilder()
        var sum = 0.0
        var kept = 0
        var previous = -1
        for (t in 0 until steps) {
            val base = offset + t * classes
            var best = 0
            var bestP = probs[base]
            for (c in 1 until classes) {
                val p = probs[base + c]
                if (p > bestP) {
                    bestP = p
                    best = c
                }
            }
            if (best != 0 && best != previous) {
                text.append(alphabet.symbols[best])
                sum += bestP
                kept++
            }
            previous = best
        }
        return Decoded(text.toString(), if (kept == 0) 0f else (sum / kept).toFloat())
    }
}

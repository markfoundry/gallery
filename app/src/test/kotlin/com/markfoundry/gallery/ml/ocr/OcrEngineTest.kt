package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.FakeRunner
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.Tensor
import com.markfoundry.gallery.perf.SizedPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The whole pipeline with fake models: detector blocks in, recogniser strings out, lines ordered and normalised. */
class OcrEngineTest {
    private val alphabet = CtcAlphabet.fromCharacters("h\ni\nx\ny")
    private val white = ArgbImage(640, 480, IntArray(640 * 480) { 0xFFFFFFFF.toInt() })

    /** Blocks of probability 0.9 as (x0, y0, x1, y1) in the 640 x 480 map. */
    private fun detector(vararg blocks: IntArray, value: Float = 0.9f) = FakeRunner(
        mapOf("x" to longArrayOf(-1, 3, -1, -1)),
        mapOf("sigmoid_0.tmp_0" to longArrayOf(-1, 1, -1, -1)),
    ) { inputs ->
        val shape = inputs.getValue("x").shape
        val h = shape[2].toInt()
        val w = shape[3].toInt()
        val p = FloatArray(h * w)
        for ((x0, y0, x1, y1) in blocks.map { it.toList() }) for (y in y0..y1) for (x in x0..x1) p[y * w + x] = value
        mapOf("sigmoid_0.tmp_0" to Tensor(longArrayOf(1, 1, h.toLong(), w.toLong()), p))
    }

    /** Answers each batch item with the next string of [texts] (as class picks), at probability [p]. */
    private fun recognizer(texts: List<String>, p: Float = 0.95f, classes: Int = alphabet.size): FakeRunner {
        var next = 0
        return FakeRunner(
            mapOf("x" to longArrayOf(-1, 3, 48, -1)),
            mapOf("softmax_11.tmp_0" to longArrayOf(-1, -1, classes.toLong())),
        ) { inputs ->
            val shape = inputs.getValue("x").shape
            val n = shape[0].toInt()
            val steps = shape[3].toInt() / 4
            val out = FloatArray(n * steps * classes) { (1f - p) / (classes - 1) }
            for (i in 0 until n) {
                val text = texts[next++ % texts.size]
                text.forEachIndexed { t, ch ->
                    val cls = alphabet.symbols.indexOf(ch.toString())
                    // A blank between two steps keeps double letters apart.
                    out[(i * steps + t * 2) * classes + cls] = p
                    for (c in 0 until classes) if (c != cls) out[(i * steps + t * 2) * classes + c] = (1f - p) / (classes - 1)
                }
            }
            mapOf("softmax_11.tmp_0" to Tensor(longArrayOf(n.toLong(), steps.toLong(), classes.toLong()), out))
        }
    }

    @Test
    fun linesComeBackTopToBottomWithTheirTextAndNormalisedBoxes() {
        // Top block 300 wide, bottom block 200 wide: the narrower crop is recognised first, then results are put back.
        val det = detector(intArrayOf(40, 60, 339, 89), intArrayOf(40, 300, 239, 329))
        val rec = recognizer(listOf("xy", "hi")) // 1st (narrow, bottom) = xy, 2nd (wide, top) = hi
        val result = OcrEngine(det, rec, alphabet).recognize(white)!!
        assertEquals(listOf("hi", "xy"), result.lines.map { it.text })
        assertEquals("hi\nxy", result.text)
        for (line in result.lines) for (p in line.quad.points) {
            assertTrue(p.x in 0f..1f)
            assertTrue(p.y in 0f..1f)
        }
        // The top line sits in the upper half of the image, the bottom one in the lower half.
        assertTrue(result.lines[0].quad.centre.y < 0.3f)
        assertTrue(result.lines[1].quad.centre.y > 0.6f)
        // Sizes the models were given: a 640 x 480 image is already multiples of 32.
        assertEquals(listOf(1L, 3L, 480L, 640L), det.calls.single().getValue("x").shape.toList())
        assertEquals(listOf(2L, 3L, 48L, 320L), rec.calls.single().getValue("x").shape.toList())
    }

    @Test
    fun aLowConfidenceLineIsNotKept() {
        val det = detector(intArrayOf(40, 60, 339, 89))
        val rec = recognizer(listOf("hi"), p = 0.4f)
        val result = OcrEngine(det, rec, alphabet).recognize(white)!!
        assertTrue(result.lines.isEmpty())
        assertEquals("", result.text)
    }

    @Test
    fun noBlocksMeansNoRecogniserRun() {
        val rec = recognizer(listOf("hi"))
        val result = OcrEngine(detector(), rec, alphabet).recognize(white)!!
        assertTrue(result.lines.isEmpty())
        assertTrue(rec.calls.isEmpty())
    }

    @Test
    fun sevenLinesAreRunInBatchesOfSixThenOne() {
        val blocks = (0 until 7).map { i -> intArrayOf(40, 10 + i * 60, 239, 39 + i * 60) }.toTypedArray()
        val rec = recognizer(listOf("hi"))
        val result = OcrEngine(detector(*blocks), rec, alphabet).recognize(white)!!
        assertEquals(listOf(6L, 1L), rec.calls.map { it.getValue("x").shape[0] })
        assertEquals(7, result.lines.size)
        // Ordered by position, whatever order they were recognised in.
        assertEquals(result.lines.map { it.quad.centre.y }.sorted(), result.lines.map { it.quad.centre.y })
    }

    @Test
    fun cancellingStopsBeforeTheNextModelRunAndGivesNothing() {
        val det = detector(intArrayOf(40, 60, 339, 89))
        val rec = recognizer(listOf("hi"))
        assertNull(OcrEngine(det, rec, alphabet).recognize(white) { true })
        assertTrue(det.calls.isEmpty())
        val rec2 = recognizer(listOf("hi"))
        var polls = 0
        // Not cancelled before the detector, cancelled once it has run.
        assertNull(OcrEngine(detector(intArrayOf(40, 60, 339, 89)), rec2, alphabet).recognize(white) { polls++ >= 1 })
        assertTrue(rec2.calls.isEmpty())
    }

    @Test
    fun aRecogniserWithAnotherClassCountIsRefused() {
        val det = detector(intArrayOf(40, 60, 339, 89))
        val rec = recognizer(listOf("hi"), classes = alphabet.size + 3)
        try {
            OcrEngine(det, rec, alphabet).recognize(white)
            fail("expected ModelLoadException")
        } catch (_: ModelLoadException) {
        }
    }

    @Test
    fun aHugePhotoIsShrunkForTheDetectorButCroppedAtFullSize() {
        val big = ArgbImage(1600, 1200, IntArray(1600 * 1200) { 0xFFFFFFFF.toInt() })
        // Detector input 960 x 704 (see DetPrepTest); a block at map (100..500, 100..140) is about 1.67 x that in the photo.
        val det = FakeRunner(mapOf("x" to longArrayOf(-1, 3, -1, -1)), mapOf("o" to longArrayOf(-1, 1, -1, -1))) { inputs ->
            val s = inputs.getValue("x").shape
            val h = s[2].toInt()
            val w = s[3].toInt()
            val p = FloatArray(h * w)
            for (y in 100..140) for (x in 100..500) p[y * w + x] = 0.9f
            mapOf("o" to Tensor(longArrayOf(1, 1, h.toLong(), w.toLong()), p))
        }
        val rec = recognizer(listOf("hi"))
        val result = OcrEngine(det, rec, alphabet).recognize(big)!!
        assertEquals(listOf(1L, 3L, 704L, 960L), det.calls.single().getValue("x").shape.toList())
        assertEquals(1, result.lines.size)
        // About x 100..500 of 960 -> 0.10..0.52 of the photo, widened a little by the unclip.
        assertTrue(result.lines[0].quad.tl.x in 0.05f..0.12f)
        assertTrue(result.lines[0].quad.tr.x in 0.5f..0.6f)
    }

    // --- The detector's input floats come from a pool (11 MB per photo at 960 px: not a new array for every photo) ---

    private fun pool() = SizedPool<FloatArray>(maxKept = 2, maxBytes = 16L shl 20, bytesPer = 4, create = { FloatArray(it) }, size = { it.size })

    @Test
    fun theDetectorsInputIsTakenFromThePoolAndGivenBackSoTheNextPhotoReusesIt() {
        val pool = pool()
        val det = detector(intArrayOf(40, 60, 339, 89))
        val engine = OcrEngine(det, recognizer(listOf("hi")), alphabet, detInputs = pool)
        engine.recognize(white)
        assertEquals("given back after the run", 1, pool.kept)
        engine.recognize(white)
        assertEquals(1, pool.kept)
        val inputs = det.calls.map { it.getValue("x").data }
        assertEquals(2, inputs.size)
        assertSame("the second photo reused the first one's array", inputs[0], inputs[1])
    }

    @Test
    fun aPooledInputGivesTheSameLinesAsAFreshOne() {
        val det = detector(intArrayOf(40, 60, 339, 89), intArrayOf(40, 300, 239, 329))
        val fresh = OcrEngine(det, recognizer(listOf("xy", "hi")), alphabet).recognize(white)!!
        val pool = pool()
        val engine = OcrEngine(detector(intArrayOf(40, 60, 339, 89), intArrayOf(40, 300, 239, 329)), recognizer(listOf("xy", "hi")), alphabet, detInputs = pool)
        // A photo of another picture first leaves stale floats in the array the next one gets.
        engine.recognize(ArgbImage(640, 480, IntArray(640 * 480) { 0xFF102030.toInt() }))
        val reused = OcrEngine(detector(intArrayOf(40, 60, 339, 89), intArrayOf(40, 300, 239, 329)), recognizer(listOf("xy", "hi")), alphabet, detInputs = pool).recognize(white)!!
        assertEquals(fresh.text, reused.text)
        assertEquals(fresh.lines.map { it.quad }, reused.lines.map { it.quad })
    }

    @Test
    fun aDetectorThatFailsStillGivesItsInputBack() {
        val pool = pool()
        val broken = FakeRunner(mapOf("x" to longArrayOf(-1, 3, -1, -1)), mapOf("o" to longArrayOf(-1))) { throw ModelLoadException("ONNX: boom") }
        try {
            OcrEngine(broken, recognizer(listOf("hi")), alphabet, detInputs = pool).recognize(white)
            fail("the failure is passed on")
        } catch (_: ModelLoadException) {
        }
        assertEquals(1, pool.kept)
    }
}

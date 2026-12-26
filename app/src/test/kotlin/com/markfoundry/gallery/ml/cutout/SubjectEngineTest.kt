package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubjectEngineTest {
    private val red = (0xFF shl 24) or (210 shl 16) or (40 shl 8) or 40
    private val blue = (0xFF shl 24) or (30 shl 16) or (60 shl 8) or 200

    /** A picture of red rectangles (left, top, right, bottom) on blue. */
    private class Scene(val w: Int, val h: Int, val red: Int, val blue: Int, vararg val rects: IntArray) {
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (rects.any { x >= it[0] && x < it[2] && y >= it[1] && y < it[3] }) red else blue
        }
        val source = object : PixelSource {
            override val width = w
            override val height = h
            override fun readRows(firstRow: Int, rows: Int, into: IntArray) = System.arraycopy(pixels, firstRow * w, into, 0, rows * w)
        }
    }

    /** A "model" that calls red things the subject (compares the normalised red and blue planes), and counts its calls. */
    private class RedModel(private val after: ((Int) -> FloatArray?)? = null) : MatteModel {
        var calls = 0
        override fun predict(input: FloatArray): FloatArray {
            calls++
            after?.invoke(calls)?.let { return it }
            val n = CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE
            return FloatArray(n) { if (input[it] > input[2 * n + it]) 0.97f else 0.02f }
        }
    }

    private fun scene() = Scene(
        800, 600, red, blue,
        intArrayOf(80, 100, 380, 500), // a big subject on the left
        intArrayOf(520, 200, 640, 320), // a smaller one on the right
        intArrayOf(700, 20, 706, 26), // a speck
    )

    private fun alphaAt(r: CutoutResult, s: Scene, x: Int, y: Int): Int = r.alpha(s.w, s.h)[y * s.w + x].toInt() and 0xFF

    @Test
    fun passOneFindsThreePartsAndAPressPicksTheOneUnderTheFinger() {
        val s = scene()
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(s.source)
        assertEquals(3, pass1.labeling.count)
        val small = engine.choose(pass1, PressPoint(580f / 800, 260f / 600, 0.015f))
        val big = engine.choose(pass1, PressPoint(200f / 800, 300f / 600, 0.015f))
        assertNotNull(small)
        assertNotNull(big)
        assertTrue(small != big)
        assertTrue("the small one is the smaller part", pass1.labeling.area(small!!) < pass1.labeling.area(big!!))
    }

    @Test
    fun aPressOnTheBackgroundFarFromAnythingPicksNothing() {
        val s = scene()
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(s.source)
        assertNull(engine.choose(pass1, PressPoint(450f / 800, 560f / 600, 0.015f)))
    }

    @Test
    fun aPressJustOffASubjectWithinTheSlopStillPicksIt() {
        val s = scene()
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(s.source)
        // 12 px to the right of the small rectangle (x = 640): well inside 0.015 of the 800 px long side (12 px), at its edge.
        assertNotNull(engine.choose(pass1, PressPoint(648f / 800, 260f / 600, 0.03f)))
        assertNull(engine.choose(pass1, PressPoint(700f / 800, 260f / 600, 0.03f)))
        // 30 px right of the rectangle is out of a 24 px slop (it is 12 cells of 2.5 px; a cell measured by the photo's height would be 22 px).
        assertNull(engine.choose(pass1, PressPoint(670f / 800, 260f / 600, 0.03f)))
        // 20 px above it, with the same slop, is in (the same share of the photo's long side, measured the same way on the short side).
        assertNotNull(engine.choose(pass1, PressPoint(580f / 800, 180f / 600, 0.03f)))
    }

    @Test
    fun aNeighbourInsideTheCropIsNotPartOfThePressedSubject() {
        // A narrow second subject 6 px right of the small one: it falls inside the small one's crop (12% margin, at least 15% of the photo).
        val s = Scene(800, 600, red, blue, intArrayOf(520, 200, 640, 320), intArrayOf(646, 220, 670, 300))
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(s.source)
        assertEquals(2, pass1.labeling.count)
        val label = engine.choose(pass1, PressPoint(580f / 800, 260f / 600, 0.015f))!!
        val cut = engine.subject(pass1, label, s.source)
        assertEquals(2, cut.layers!!.size)
        assertEquals(255, alphaAt(cut, s, 580, 260))
        assertEquals("the neighbour, inside the crop, is out", 0, alphaAt(cut, s, 650, 260))
    }

    @Test
    fun theLiftedSubjectIsOnlyTheOneThatWasPressed() {
        val s = scene()
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(s.source)
        val label = engine.choose(pass1, PressPoint(580f / 800, 260f / 600, 0.015f))!!
        val cut = engine.subject(pass1, label, s.source)
        assertEquals("pass 2 was accepted", 2, cut.layers!!.size)
        assertEquals("the small one is in", 255, alphaAt(cut, s, 580, 260))
        assertEquals("the big one is out", 0, alphaAt(cut, s, 200, 300))
        assertEquals("the speck is out", 0, alphaAt(cut, s, 703, 23))
        assertEquals("the background is out", 0, alphaAt(cut, s, 450, 560))
    }

    @Test
    fun passTwoRunsOnACropSoASmallSubjectFillsTheModelsInput() {
        val s = scene()
        val inputs = ArrayList<FloatArray>()
        val model = MatteModel { input ->
            inputs += input
            RedModel().predict(input)
        }
        val engine = SubjectEngine(model)
        val pass1 = engine.matte(s.source)
        val label = engine.choose(pass1, PressPoint(580f / 800, 260f / 600, 0.015f))!!
        engine.subject(pass1, label, s.source)
        assertEquals("pass 1 and pass 2", 2, inputs.size)
        val n = CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE
        // Share of red pixels (red plane above blue plane) in each input: the crop is mostly the subject, the photo is not.
        fun redShare(a: FloatArray) = (0 until n).count { a[it] > a[2 * n + it] }.toFloat() / n
        assertTrue("whole photo ${redShare(inputs[0])}", redShare(inputs[0]) < 0.4f)
        assertTrue("crop ${redShare(inputs[1])}", redShare(inputs[1]) > 0.5f)
    }

    @Test
    fun aSubjectThatFillsMostOfThePictureSkipsPassTwo() {
        val s = Scene(800, 600, red, blue, intArrayOf(40, 30, 760, 570))
        val model = RedModel()
        val engine = SubjectEngine(model)
        val pass1 = engine.matte(s.source)
        val label = engine.choose(pass1, null)!!
        val cut = engine.subject(pass1, label, s.source)
        assertEquals(1, model.calls)
        assertEquals(1, cut.layers!!.size)
    }

    @Test
    fun passTwoIsNotTrustedWhenItsAnswerDisagreesWithPassOne() {
        val s = scene()
        // The second call answers with nothing at all.
        val model = RedModel(after = { call -> if (call >= 2) FloatArray(CutoutSizing.MODEL_SIZE * CutoutSizing.MODEL_SIZE) else null })
        val engine = SubjectEngine(model)
        val pass1 = engine.matte(s.source)
        val label = engine.choose(pass1, PressPoint(580f / 800, 260f / 600, 0.015f))!!
        val cut = engine.subject(pass1, label, s.source)
        assertEquals("pass 1's pick stands alone", 1, cut.layers!!.size)
        assertEquals(255, alphaAt(cut, s, 580, 260))
        assertEquals(0, alphaAt(cut, s, 200, 300))
    }

    @Test
    fun passTwoOfAnotherObjectDoesNotLetItIn() {
        val s = scene()
        // The second call answers with the whole right-hand half of the crop only if it is not the pick: a part elsewhere.
        val n = CutoutSizing.MODEL_SIZE
        val elsewhere = FloatArray(n * n) { if (it % n < n / 5 && it / n < n / 5) 1f else 0f }
        val model = RedModel(after = { call -> if (call >= 2) elsewhere else null })
        val engine = SubjectEngine(model)
        val pass1 = engine.matte(s.source)
        val label = engine.choose(pass1, PressPoint(580f / 800, 260f / 600, 0.015f))!!
        val cut = engine.subject(pass1, label, s.source)
        assertEquals(1, cut.layers!!.size)
    }

    @Test
    fun withoutAPickTheCutOutIsTheModelsWholeAnswerAsItIs() {
        val s = scene()
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(s.source)
        // Nothing is cut away from pass 1 itself (the Cut out screen with no pick uses it as it is): both subjects and the speck are in it...
        assertEquals(null, pass1.layers)
        assertEquals(255, alphaAt(pass1, s, 200, 300))
        assertEquals(255, alphaAt(pass1, s, 580, 260))
        assertEquals("the speck stays", 255, alphaAt(pass1, s, 703, 23))
        // ...while a pick keeps its own part only.
        val label = engine.choose(pass1, PressPoint(580f / 800, 260f / 600, 0.015f))!!
        val picked = engine.subject(pass1, label, s.source)
        assertEquals(255, alphaAt(picked, s, 580, 260))
        assertEquals(0, alphaAt(picked, s, 200, 300))
        assertEquals(0, alphaAt(picked, s, 703, 23))
    }

    @Test
    fun withoutAPickAThinThingAndAGapBetweenPartsAreKept() {
        // A block with a leash: a 4 px wide red line, 60 px long, leaving it; and a ring (a red block with a 40 x 40 window).
        val s = Scene(800, 600, red, blue, intArrayOf(100, 100, 300, 300), intArrayOf(300, 198, 360, 202), intArrayOf(500, 100, 700, 300))
        val ring = IntArray(s.w * s.h) { s.pixels[it] }
        for (y in 180 until 220) for (x in 560 until 640) ring[y * s.w + x] = blue
        val source = object : PixelSource {
            override val width = s.w
            override val height = s.h
            override fun readRows(firstRow: Int, rows: Int, into: IntArray) = System.arraycopy(ring, firstRow * s.w, into, 0, rows * s.w)
        }
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(source)
        val all = pass1.alpha(s.w, s.h)
        assertEquals("the window of the ring is open: its background is not filled", 0, all[200 * s.w + 600].toInt() and 0xFF)
        assertTrue("the leash is still there: ${all[200 * s.w + 330].toInt() and 0xFF}", (all[200 * s.w + 330].toInt() and 0xFF) > 100)
    }

    @Test
    fun aPressedPartGetsItsSmallPocketsClosed() {
        // A red block with a 3 x 3 pixel blue hole (about one matte cell) and a big blue window.
        val s = Scene(800, 600, red, blue, intArrayOf(100, 100, 700, 500))
        val holey = IntArray(s.w * s.h) { s.pixels[it] }
        for (y in 300 until 303) for (x in 300 until 303) holey[y * s.w + x] = blue
        for (y in 150 until 250) for (x in 450 until 600) holey[y * s.w + x] = blue
        val source = object : PixelSource {
            override val width = s.w
            override val height = s.h
            override fun readRows(firstRow: Int, rows: Int, into: IntArray) = System.arraycopy(holey, firstRow * s.w, into, 0, rows * s.w)
        }
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(source)
        val picked = engine.subject(pass1, engine.choose(pass1, PressPoint(0.3f, 0.6f, 0.015f))!!, source)
        assertEquals("the speck of blue is closed", 255, picked.alpha(s.w, s.h)[301 * s.w + 301].toInt() and 0xFF)
        assertEquals("the big window stays open", 0, picked.alpha(s.w, s.h)[200 * s.w + 520].toInt() and 0xFF)
    }

    @Test
    fun noPressPicksTheBiggestSubject() {
        val s = scene()
        val engine = SubjectEngine(RedModel())
        val pass1 = engine.matte(s.source)
        val label = engine.choose(pass1, null)!!
        assertEquals(pass1.labeling.area(label), (1..pass1.labeling.count).maxOf { pass1.labeling.area(it) })
    }

    @Test
    fun aCropSmallerThanTheModelsInputIsSmoothedNotBlocky() {
        val src = object : PixelSource {
            override val width = 2
            override val height = 1
            override fun readRows(firstRow: Int, rows: Int, into: IntArray) {
                into[0] = (0xFF shl 24) or 0
                into[1] = (0xFF shl 24) or (200 shl 16)
            }
        }
        val up = UpscaledSource(src, 8, 4)
        val row = IntArray(8 * 4)
        up.readRows(0, 4, row)
        val reds = (0 until 8).map { (row[it] shr 16) and 0xFF }
        assertEquals("non-decreasing and ends at the source's own", reds, reds.sorted())
        assertEquals(0, reds.first())
        assertEquals(200, reds.last())
        assertTrue("an in-between value, not two blocks", reds.toSet().size > 4)
    }
}

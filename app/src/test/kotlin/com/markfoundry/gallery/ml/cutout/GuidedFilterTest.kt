package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedFilterTest {
    private fun planes(s: SyntheticScene): Array<FloatArray> = Array(3) { c -> FloatArray(s.w * s.h) { ((s.pixels[it] shr (16 - 8 * c)) and 0xFF) / 255f } }

    @Test
    fun aFlatGuideLeavesTheMatteAsItsWindowMean() {
        // With no colour variance a is 0 and q is the mean of p over the window: here a constant stays constant.
        val w = 12
        val h = 9
        val g = FloatArray(w * h) { 0.4f }
        val p = FloatArray(w * h) { 0.7f }
        val out = FloatArray(w * h)
        GuidedFilter(w, h, 2).filter(w, h, g, g, g, p, out)
        for (v in out) assertEquals(0.7f, v, 1e-5f)
    }

    @Test
    fun aMatteThatIsAnAffineFunctionOfTheGuideComesBackUnchanged() {
        // The model of the filter is exactly this, so q = p wherever the window sees enough variance (eps is small next to it).
        val w = 40
        val h = 40
        val r = FloatArray(w * h) { (it % w) / 39f }
        val g = FloatArray(w * h) { (it / w) / 39f }
        val b = FloatArray(w * h) { 0.3f }
        val p = FloatArray(w * h) { 0.2f + 0.5f * r[it] + 0.1f * g[it] }
        val out = FloatArray(w * h)
        GuidedFilter(w, h, 3, eps = 1e-6f).filter(w, h, r, g, b, p, out)
        for (i in out.indices) assertEquals("pixel $i", p[i], out[i], 2e-3f)
    }

    @Test
    fun theFilterIsTheSameForATileAndForThePictureItWasCutFrom() {
        // Tiling with a halo of 2 radii must not change the answer inside the tile.
        val s = SyntheticScene(120, 90)
        val (r, g, b) = planes(s)
        val p = FloatArray(s.w * s.h) { (s.coarse(4)[it].toInt() and 0xFF) / 255f }
        val whole = FloatArray(s.w * s.h)
        val radius = 3
        GuidedFilter(s.w, s.h, radius).filter(s.w, s.h, r, g, b, p, whole)
        val x0 = 30
        val y0 = 20
        val tw = 40
        val th = 30
        val halo = 2 * radius + 1
        val rx0 = x0 - halo
        val ry0 = y0 - halo
        val rw = tw + 2 * halo
        val rh = th + 2 * halo
        fun cut(src: FloatArray) = FloatArray(rw * rh) { src[(ry0 + it / rw) * s.w + rx0 + it % rw] }
        val tile = FloatArray(rw * rh)
        GuidedFilter(rw, rh, radius).filter(rw, rh, cut(r), cut(g), cut(b), cut(p), tile)
        for (y in y0 until y0 + th) for (x in x0 until x0 + tw) {
            assertEquals("($x,$y)", whole[y * s.w + x], tile[(y - ry0) * rw + (x - rx0)], 1e-4f)
        }
    }

    /** The refined alpha of [coarse] through the real tile loop. */
    private fun refined(s: SyntheticScene, coarse: ByteArray) = EdgeRefiner.refine(s.source, coarse)

    @Test
    fun refiningASoftOffsetMatteBringsTheEdgeCloserToTheTruth() {
        val s = SyntheticScene(1280, 960)
        // The model's answer stretched: soft (a box blur of radius 6, twice) and 3 px off to the lower right.
        val coarse = s.coarse(blur = 6, dx = 3, dy = 2)
        val before = s.bandError(coarse, reach = 16)
        val after = s.bandError(refined(s, coarse), reach = 16)
        println("boundary error before=$before after=$after")
        // The stated margin: at most 40% of the error before.
        assertTrue("before $before, after $after", after < 0.4 * before)
    }

    @Test
    fun aSubjectOnASimilarColouredBackgroundDoesNotLeakOrLoseMore() {
        for (kind in listOf(SyntheticScene.Kind.SIMILAR, SyntheticScene.Kind.CLOSE)) {
            val s = SyntheticScene(1280, 960, kind)
            val coarse = s.coarse(blur = 6)
            val out = refined(s, coarse)
            println("$kind: leak before=${s.leak(coarse)} after=${s.leak(out)} loss before=${s.loss(coarse)} after=${s.loss(out)} err before=${s.bandError(coarse, 16)} after=${s.bandError(out, 16)}")
            assertTrue("$kind leaks no more than the soft matte did", s.leak(out) <= s.leak(coarse) * 1.05 + 1e-4)
            assertTrue("$kind loses no more than the soft matte did", s.loss(out) <= s.loss(coarse) * 1.05 + 1e-4)
            assertTrue("$kind is no worse at the edge", s.bandError(out, 16) <= s.bandError(coarse, 16) * 1.05)
        }
    }

    @Test
    fun outsideTheBandNothingIsFilteredAndSureBackgroundIsZero() {
        val s = SyntheticScene(1280, 960)
        // The model's answer with a faint haze (alpha 10 of 255) over the background and 0.97 (247) inside the subject.
        val coarse = s.coarse(blur = 6).let { c -> ByteArray(c.size) { Math.round(0.04f * 255 + 0.93f * (c[it].toInt() and 0xFF)).toByte() } }
        val out = refined(s, coarse)
        val set = BooleanArray(s.w * s.h) { s.truth[it] >= 0.5f }
        val far = Morphology.dilate(set, s.w, s.h, 60)
        for (i in out.indices) if (!far[i]) assertEquals("haze far from the subject is gone", 0, out[i].toInt() and 0xFF)
        val inner = Morphology.erode(set, s.w, s.h, 60)
        var changedInside = 0
        for (i in out.indices) if (inner[i] && out[i] != coarse[i]) changedInside++
        assertEquals("deep inside, the model's own values stay", 0, changedInside)
    }

    @Test
    fun tilingChangesNothing() {
        val s = SyntheticScene(640, 480)
        val coarse = s.coarse(blur = 4, dx = 2, dy = 1)
        val tiled = EdgeRefiner.refine(s.source, coarse, tile = 100)
        val single = EdgeRefiner.refine(s.source, coarse, tile = 100_000)
        var off = 0
        for (i in tiled.indices) {
            val d = Math.abs((tiled[i].toInt() and 0xFF) - (single[i].toInt() and 0xFF))
            assertTrue("pixel $i differs by $d", d <= 1)
            if (d != 0) off++
        }
        assertTrue("$off pixels differ in the last digit", off < tiled.size / 1000)
    }

    @Test
    fun noPixelOfSureBackgroundKeepsTheModelsFaintHaze() {
        val s = SyntheticScene(640, 480)
        val coarse = s.coarse(blur = 3)
        val hazy = ByteArray(coarse.size) { (coarse[it].toInt() and 0xFF).coerceAtLeast(9).toByte() }
        val out = refined(s, hazy)
        assertEquals(0, out[0].toInt() and 0xFF)
        assertEquals(0, out[out.size - 1].toInt() and 0xFF)
    }
}

package com.markfoundry.gallery.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorTest {
    private fun plan(vararg pairs: Pair<AdjustParam, Int>, filter: FilterChoice = FilterChoice()): ColorPlan {
        var a = Adjustments()
        for ((p, v) in pairs) a = a.with(p, v)
        return ColorPlan(a, filter)
    }

    private val midGrey = Pixels.rgb(128, 128, 128)
    private val muted = Pixels.rgb(140, 120, 110)
    private val strong = Pixels.rgb(220, 40, 30)

    @Test
    fun noEditIsBitExactForEveryValue() {
        val p = plan()
        assertTrue(p.isIdentity)
        for (v in 0..255) assertEquals(Pixels.rgb(v, 255 - v, v / 2), p.apply(Pixels.rgb(v, 255 - v, v / 2)))
    }

    @Test
    fun tablesAreExactAtZeroEvenWhenOtherStepsRun() {
        // Saturation +0 vibrance +0 but a filter at 0%: still identity.
        assertTrue(plan(filter = FilterChoice("warm", 0)).isIdentity)
        // A no-op table followed by a real step must not shift any value by rounding.
        val p = plan(AdjustParam.SATURATION to 1)
        assertEquals(midGrey, p.apply(midGrey))
    }

    @Test
    fun brightnessIsMonotonicAndMovesTheRightWay() {
        val up = plan(AdjustParam.EXPOSURE to 50)
        val down = plan(AdjustParam.EXPOSURE to -50)
        var last = -1
        for (v in 0..255) {
            val out = Pixels.r(up.apply(Pixels.rgb(v, v, v)))
            assertTrue("v=$v", out >= last)
            last = out
        }
        assertTrue(Pixels.r(up.apply(midGrey)) > 128)
        assertTrue(Pixels.r(down.apply(midGrey)) < 128)
        // Full +1 stop doubles linear light: 50% grey (0.214 linear) becomes about 0.43 linear = sRGB 0.68.
        assertEquals(176f, Pixels.r(plan(AdjustParam.EXPOSURE to 100).apply(midGrey)).toFloat(), 3f)
    }

    @Test
    fun contrastSpreadsAndFlattens() {
        val dark = Pixels.rgb(60, 60, 60)
        val light = Pixels.rgb(190, 190, 190)
        val more = plan(AdjustParam.CONTRAST to 80)
        val less = plan(AdjustParam.CONTRAST to -80)
        assertTrue(Pixels.r(more.apply(dark)) < 60 && Pixels.r(more.apply(light)) > 190)
        assertTrue(Pixels.r(less.apply(dark)) > 60 && Pixels.r(less.apply(light)) < 190)
        assertEquals(128f, Pixels.r(more.apply(midGrey)).toFloat(), 1f)
    }

    @Test
    fun highlightsAndShadowsWorkOnTheirOwnHalf() {
        val dark = Pixels.rgb(40, 40, 40)
        val light = Pixels.rgb(225, 225, 225)
        val hi = plan(AdjustParam.HIGHLIGHTS to -100)
        assertTrue(Pixels.r(hi.apply(light)) < 225)
        assertEquals(40, Pixels.r(hi.apply(dark)))
        val sh = plan(AdjustParam.SHADOWS to 100)
        assertTrue(Pixels.r(sh.apply(dark)) > 40)
        assertEquals(225, Pixels.r(sh.apply(light)))
    }

    @Test
    fun saturationMinus100IsGrey() {
        val out = plan(AdjustParam.SATURATION to -100).apply(strong)
        assertEquals(Pixels.r(out).toFloat(), Pixels.g(out).toFloat(), 1f)
        assertEquals(Pixels.g(out).toFloat(), Pixels.b(out).toFloat(), 1f)
    }

    @Test
    fun vibranceMovesMutedColoursMoreThanStrongOnes() {
        val p = plan(AdjustParam.VIBRANCE to 100)
        fun spread(c: Int) = maxOf(Pixels.r(c), Pixels.g(c), Pixels.b(c)) - minOf(Pixels.r(c), Pixels.g(c), Pixels.b(c))
        val mutedGain = spread(p.apply(muted)).toFloat() / spread(muted)
        val strongGain = spread(p.apply(strong)).toFloat() / spread(strong)
        assertTrue("muted $mutedGain strong $strongGain", mutedGain > strongGain)
    }

    @Test
    fun warmthAndTintShiftTheRightChannels() {
        val warm = plan(AdjustParam.WARMTH to 100).apply(midGrey)
        assertTrue(Pixels.r(warm) > 128 && Pixels.b(warm) < 128)
        val cool = plan(AdjustParam.WARMTH to -100).apply(midGrey)
        assertTrue(Pixels.r(cool) < 128 && Pixels.b(cool) > 128)
        val magenta = plan(AdjustParam.TINT to 100).apply(midGrey)
        assertTrue(Pixels.g(magenta) < 128)
    }

    @Test
    fun autoBrightensDarkAndDarkensBrightPictures() {
        val dark = IntArray(256).also { it[30] = 1000 }
        val bright = IntArray(256).also { it[230] = 1000 }
        assertTrue(AutoAdjust.compute(dark)[AdjustParam.EXPOSURE] > 20)
        assertTrue(AutoAdjust.compute(bright)[AdjustParam.EXPOSURE] < -20)
    }

    @Test
    fun autoAddsContrastToFlatPicturesAndRecoversClipping() {
        val flat = IntArray(256).also { for (i in 110..140) it[i] = 100 }
        assertTrue(AutoAdjust.compute(flat)[AdjustParam.CONTRAST] > 20)
        val wide = IntArray(256) { 10 }
        assertEquals(0, AutoAdjust.compute(wide)[AdjustParam.CONTRAST])
        val clipped = IntArray(256) { 10 }.also { it[255] = 500 }
        assertTrue(AutoAdjust.compute(clipped)[AdjustParam.HIGHLIGHTS] < 0)
        val crushed = IntArray(256) { 10 }.also { it[0] = 500 }
        assertTrue(AutoAdjust.compute(crushed)[AdjustParam.SHADOWS] > 0)
        // Auto only ever sets its four controls.
        val a = AutoAdjust.compute(crushed)
        for (p in AdjustParam.entries - AdjustParam.AUTO.toSet()) assertEquals(0, a[p])
    }

    @Test
    fun histogramCountsLuma() {
        val h = AutoAdjust.histogram(TestImages.solid(64, 64, midGrey))
        assertEquals(h.sum(), h[128])
        assertTrue(h.sum() > 1000)
    }

    @Test
    fun twelveFiltersWithTheDesignsTenFirst() {
        assertEquals(12, Filters.all.size)
        assertEquals(
            listOf("None", "Vivid", "Warm", "Cool", "Fade", "Film", "Mono", "Noir", "Sepia", "Dusk"),
            Filters.all.take(10).map { it.name },
        )
        assertEquals(Filters.all.size, Filters.all.map { it.id }.toSet().size)
        assertEquals(Filters.NONE, Filters.byId("no-such-filter").id)
    }

    @Test
    fun everyFilterLooksDifferent() {
        val src = TestImages.scene(48, 32)
        val outs = Filters.all.associate { f ->
            val p = ColorPlan(Adjustments(), FilterChoice(f.id, 100))
            f.id to IntArray(src.pixels.size) { p.apply(src.pixels[it]) }
        }
        val ids = outs.keys.toList()
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            val d = TestImages.meanDiff(IntRaster(48, 32, outs.getValue(ids[i])), IntRaster(48, 32, outs.getValue(ids[j])))
            assertTrue("${ids[i]} vs ${ids[j]}: $d", d > 1.5)
        }
    }

    @Test
    fun noneAndZeroIntensityRestoreTheImageExactly() {
        val src = TestImages.scene(40, 30)
        for (choice in listOf(FilterChoice(Filters.NONE, 100), FilterChoice("noir", 0))) {
            val p = ColorPlan(Adjustments(), choice)
            for (px in src.pixels) assertEquals(px, p.apply(px))
        }
    }

    @Test
    fun intensityBlendsTowardTheFullFilter() {
        val half = ColorPlan(Adjustments(), FilterChoice("mono", 50)).apply(strong)
        val full = ColorPlan(Adjustments(), FilterChoice("mono", 100)).apply(strong)
        assertEquals(Pixels.r(full), Pixels.g(full))
        assertNotEquals(Pixels.r(half), Pixels.g(half))
        val midR = (Pixels.r(strong) + Pixels.r(full)) / 2f
        assertEquals(midR, Pixels.r(half).toFloat(), 2f)
    }
}

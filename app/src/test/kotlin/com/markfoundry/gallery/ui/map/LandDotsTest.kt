package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.bestMeanMs
import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LandDotsTest {
    private val mask = LandMask.decode(File("src/main/assets/map/land_0p25.bin").readBytes())!!

    /** Every land dot of [grid] that falls on the canvas (with [margin]), the slow way. */
    private fun brute(grid: LandGrid, view: MapView, w: Float, h: Float, margin: Float): Set<Pair<Int, Int>> {
        val found = HashSet<Pair<Int, Int>>()
        for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
            if (!grid.isLandCell(r, c)) continue
            val x = view.x(grid.centerLon(c), w)
            val y = view.y(grid.centerLat(r), h)
            if (x >= -margin && x <= w + margin && y >= -margin && y <= h + margin) found += r to c
        }
        return found
    }

    private fun dots(grid: LandGrid, view: MapView, w: Float, h: Float, margin: Float, capacity: Int = 400_000): Pair<Int, FloatArray> {
        val out = FloatArray(capacity)
        return LandDots.collect(grid, view, w, h, margin, out) to out
    }

    @Test
    fun theLevelIsTheFinestWhoseDotsAreFarEnoughApart() {
        // 0.25 degree cells at 3 px a degree are 0.75 px apart; level 4 (4 degree cells) is the first at least 12 px.
        assertEquals(4, LandDots.levelFor(3.0, 12f))
        assertEquals(0, LandDots.levelFor(1000.0, 12f))
        assertEquals(LandMask.MAX_LEVEL, LandDots.levelFor(0.01, 12f))
        assertEquals(0, LandDots.levelFor(48.0, 12f)) // 0.25 degrees is exactly 12 px
        assertEquals(1, LandDots.levelFor(47.9, 12f))
        var last = LandMask.MAX_LEVEL + 1
        var scale = 0.5
        while (scale < 5000) {
            val k = LandDots.levelFor(scale, 12f)
            assertTrue("finer as the scale grows", k <= last)
            last = k
            scale *= 1.3
        }
    }

    @Test
    fun everyDotIsOnLandAndOnTheCanvas() {
        val w = 1080f
        val h = 2000f
        val view = MapView(lat = 20.0, lon = 10.0, scale = 3.0).clamped(w, h, 6000.0)
        val k = LandDots.levelFor(view.scale, 36f)
        val grid = mask.level(k)
        val (n, xy) = dots(grid, view, w, h, margin = 0f)
        assertTrue("some land at the world view: $n", n > 200)
        for (i in 0 until n) {
            val x = xy[2 * i]
            val y = xy[2 * i + 1]
            assertTrue("x $x", x in 0f..w)
            assertTrue("y $y", y in 0f..h)
            assertTrue("dot $i at $x,$y is land", grid.isLand(view.lat(y, h), view.lon(x, w)))
        }
    }

    @Test
    fun cullingFindsTheSameDotsAsLookingAtEveryCell() {
        val rnd = Random(3)
        repeat(25) {
            val w = 400f + rnd.nextInt(1200)
            val h = 400f + rnd.nextInt(1800)
            val scale = 2.0 + rnd.nextDouble() * 80
            val view = MapView(rnd.nextDouble() * 140 - 70, rnd.nextDouble() * 340 - 170, scale).clamped(w, h, 6000.0)
            val grid = mask.level(LandDots.levelFor(view.scale, 14f))
            val margin = rnd.nextInt(40).toFloat()
            val expected = brute(grid, view, w, h, margin)
            val (n, _) = dots(grid, view, w, h, margin)
            assertEquals("view $view on ${w}x$h margin $margin", expected.size, n)
        }
    }

    @Test
    fun theBufferCapsTheCountWithoutOverrunning() {
        val w = 1080f
        val h = 2000f
        val view = MapView(0.0, 0.0, 3.0).clamped(w, h, 6000.0)
        val grid = mask.level(2)
        val full = dots(grid, view, w, h, 0f).first
        assertTrue(full > 100)
        val out = FloatArray(2 * 50)
        assertEquals(50, LandDots.collect(grid, view, w, h, 0f, out))
        assertEquals(0, LandDots.collect(grid, view, w, h, 0f, FloatArray(0)))
    }

    @Test
    fun aViewOverTheOceanHasNoDots() {
        val w = 1080f
        val h = 1000f
        // Mid Pacific, zoomed to about 30 degrees across: nothing but water.
        val view = MapView(0.0, -150.0, 36.0).clamped(w, h, 6000.0)
        assertEquals(0, dots(mask.level(0), view, w, h, 0f).first)
    }

    @Test
    fun theDensestViewAPhoneDrawsCullsWellInsideAFrame() {
        // 1080 x 2400 px, land dots at the closest spacing the map keeps (4 dp, 10.5 px at 2.625 px/dp): over 20,000 dots.
        // Measured 0.09 ms on the development machine; the limit, 0.5 ms, is about a thirtieth of a 60 Hz frame (MapPerf.kt).
        val w = 1080f
        val h = 2400f
        val view = MapView(lat = 20.0, lon = 20.0, scale = 42.0).clamped(w, h, 6000.0)
        val grid = mask.level(0)
        val out = FloatArray(2 * 120_000)
        var n = 0
        val ms = bestMeanMs { n = LandDots.collect(grid, view, w, h, 40f, out) }
        assertTrue("$n dots", n > 15_000)
        assertTrue("collecting $n dots took $ms ms", ms < 0.5)
    }

    @Test
    fun aViewOfMoreThanThirtyThousandLandDotsCullsFast() {
        // Denser than the screen ever draws (it keeps dots 11 px or more apart): 0.25 degree cells 3 px apart on a tablet
        // canvas, the buffer full at 120,000 dots. Measured 0.7 ms; limited to a quarter of a frame.
        val w = 1600f
        val h = 2400f
        val view = MapView(lat = 20.0, lon = 20.0, scale = 12.0).clamped(w, h, 6000.0)
        val grid = mask.level(0)
        val out = FloatArray(2 * 120_000)
        var n = 0
        val ms = bestMeanMs { n = LandDots.collect(grid, view, w, h, 40f, out) }
        assertTrue("$n dots", n > 30_000)
        assertTrue("collecting $n dots took $ms ms", ms < 4.0)
    }

    @Test
    fun farTooCoarseAGapFadesTheDotsOut() {
        // Zoomed past the finest grid the dots drift apart: full strength up to a pitch, then fading to nothing.
        assertEquals(1f, LandDots.strength(pitchPx = 20f, fadeFromPx = 40f, fadeToPx = 120f), 1e-6f)
        assertEquals(1f, LandDots.strength(40f, 40f, 120f), 1e-6f)
        assertEquals(0.5f, LandDots.strength(80f, 40f, 120f), 1e-6f)
        assertEquals(0f, LandDots.strength(120f, 40f, 120f), 1e-6f)
        assertEquals(0f, LandDots.strength(900f, 40f, 120f), 1e-6f)
    }

    @Test
    fun dotSizeFollowsTheSpacingWithinLimits() {
        assertEquals(6f, LandDots.diameter(pitchPx = 12f, share = 0.5f, minPx = 2f, maxPx = 10f), 1e-6f)
        assertEquals(2f, LandDots.diameter(2f, 0.5f, 2f, 10f), 1e-6f)
        assertEquals(10f, LandDots.diameter(400f, 0.5f, 2f, 10f), 1e-6f)
    }
}

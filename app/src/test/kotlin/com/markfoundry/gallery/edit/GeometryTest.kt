package com.markfoundry.gallery.edit

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    private fun mapIndex(plan: GeometryPlan, x: Int, y: Int): Pair<Double, Double> =
        plan.toStored.x(x.toDouble(), y.toDouble()) - 0.5 to plan.toStored.y(x.toDouble(), y.toDouble()) - 0.5

    @Test
    fun identityMapsEveryPixelToItselfExactly() {
        val frame = SourceFrame(37, 23)
        val plan = GeometryMath.plan(frame, Geometry())
        assertEquals(37, plan.outWidth)
        assertEquals(23, plan.outHeight)
        for ((x, y) in listOf(0 to 0, 36 to 22, 17 to 9)) {
            val (u, v) = mapIndex(plan, x, y)
            assertEquals(x.toDouble(), u, 0.0)
            assertEquals(y.toDouble(), v, 0.0)
        }
    }

    /** Where stored pixel (0, 0) ends up, per EXIF orientation, for a 4 x 2 stored image. */
    @Test
    fun everyExifOrientationPutsTheFirstStoredPixelInTheRightCorner() {
        val expectedCorner = mapOf(
            1 to (0 to 0), 2 to (3 to 0), 3 to (3 to 1), 4 to (0 to 1),
            5 to (0 to 0), 6 to (1 to 0), 7 to (1 to 3), 8 to (0 to 3),
        )
        for ((o, corner) in expectedCorner) {
            val frame = SourceFrame(4, 2, o)
            val plan = GeometryMath.plan(frame, Geometry())
            val (w, h) = if (o >= 5) 2 to 4 else 4 to 2
            assertEquals("width for $o", w, plan.outWidth)
            assertEquals("height for $o", h, plan.outHeight)
            val (u, v) = mapIndex(plan, corner.first, corner.second)
            assertEquals("u for $o", 0.0, u, 1e-9)
            assertEquals("v for $o", 0.0, v, 1e-9)
        }
    }

    @Test
    fun quarterTurnClockwiseSwapsSizeAndMovesTopLeftToTopRight() {
        val frame = SourceFrame(4, 2)
        val plan = GeometryMath.plan(frame, Geometry(quarterTurns = 1))
        assertEquals(2, plan.outWidth)
        assertEquals(4, plan.outHeight)
        val (u, v) = mapIndex(plan, 1, 0)
        assertEquals(0.0, u, 1e-9)
        assertEquals(0.0, v, 1e-9)
    }

    @Test
    fun flipMirrorsColumns() {
        val plan = GeometryMath.plan(SourceFrame(10, 5), Geometry(flipH = true))
        val (u, v) = mapIndex(plan, 0, 3)
        assertEquals(9.0, u, 1e-9)
        assertEquals(3.0, v, 1e-9)
    }

    @Test
    fun cropSizesTheOutputAndOffsetsTheSource() {
        val plan = GeometryMath.plan(SourceFrame(100, 50), Geometry(crop = NormRect(0.1f, 0.2f, 0.6f, 1f)))
        assertEquals(50, plan.outWidth)
        assertEquals(40, plan.outHeight)
        val (u, v) = mapIndex(plan, 0, 0)
        assertEquals(10.0, u, 1e-4)
        assertEquals(10.0, v, 1e-4)
    }

    @Test
    fun outScaleShrinksTheOutputButKeepsTheMapping() {
        val plan = GeometryMath.plan(SourceFrame(400, 200), Geometry(), outScale = 0.25)
        assertEquals(100, plan.outWidth)
        assertEquals(50, plan.outHeight)
        // Output pixel 0 covers stored 0..4: its centre is stored 2.0 (continuous), index 1.5.
        val (u, _) = mapIndex(plan, 0, 0)
        assertEquals(1.5, u, 1e-9)
    }

    @Test
    fun straightenNeverShowsEmptyCorners() {
        val rnd = Random(3)
        repeat(300) {
            val frame = SourceFrame(200 + rnd.nextInt(3000), 200 + rnd.nextInt(3000), 1 + rnd.nextInt(8))
            val l = rnd.nextFloat() * 0.5f
            val t = rnd.nextFloat() * 0.5f
            val crop = NormRect(l, t, l + 0.05f + rnd.nextFloat() * (0.95f - l), t + 0.05f + rnd.nextFloat() * (0.95f - t)).clamped()
            val g = Geometry(crop = crop, straighten = rnd.nextFloat() * 90 - 45, quarterTurns = rnd.nextInt(4), flipH = rnd.nextBoolean())
            val plan = GeometryMath.plan(frame, g)
            assertTrue("corners for $frame $g", GeometryMath.cornersInside(plan, frame))
            if (g.straighten != 0f) assertTrue(plan.coverScale >= 1.0)
        }
    }

    @Test
    fun straightenZoomsInJustEnough() {
        val frame = SourceFrame(1000, 1000)
        val plan = GeometryMath.plan(frame, Geometry(straighten = 45f))
        // A full square turned by 45 degrees needs sqrt(2) to cover itself.
        assertEquals(Math.sqrt(2.0), plan.coverScale, 1e-6)
        assertEquals(1.0, GeometryMath.plan(frame, Geometry(straighten = 0f)).coverScale, 0.0)
    }

    @Test
    fun positiveStraightenTurnsThePictureClockwise() {
        // Content at the top centre of the output comes from slightly left of the top centre of the source.
        val frame = SourceFrame(1000, 1000)
        val plan = GeometryMath.plan(frame, Geometry(straighten = 10f))
        val (u, _) = mapIndex(plan, 500, 0)
        assertTrue("u=$u", u < 499.5)
    }

    @Test
    fun aspectChipsLockTheFrameToTheirRatio() {
        val uw = 4000
        val uh = 3000
        for (a in Aspect.entries.filter { it.ratio != null }) {
            val r = GeometryMath.aspectCrop(a, uw, uh, NormRect.FULL)
            val ratio = (r.width * uw) / (r.height * uh)
            assertEquals(a.label, a.ratio!!, ratio, 0.001f)
            assertTrue(a.label, r.left >= 0f && r.top >= 0f && r.right <= 1f && r.bottom <= 1f)
            assertTrue(a.label, r.width >= 0.999f || r.height >= 0.999f)
        }
        assertEquals(NormRect.FULL, GeometryMath.aspectCrop(Aspect.ORIGINAL, uw, uh, NormRect(0.2f, 0.2f, 0.4f, 0.4f)))
        val free = NormRect(0.2f, 0.2f, 0.4f, 0.4f)
        assertEquals(free, GeometryMath.aspectCrop(Aspect.FREE, uw, uh, free))
    }

    @Test
    fun aspectCropStaysCentredOnTheCurrentCropButInside() {
        val r = GeometryMath.aspectCrop(Aspect.SQUARE, 4000, 3000, NormRect(0.8f, 0f, 1f, 1f))
        assertEquals(1f, r.right, 1e-6f)
        assertEquals(0.75f, r.width, 1e-6f)
    }

    @Test
    fun cropNeverGoesUnder64Pixels() {
        val r = GeometryMath.atLeastPixels(NormRect(0.5f, 0.5f, 0.501f, 0.501f), 4000, 3000)
        assertTrue(r.width * 4000 >= 63.99f)
        assertTrue(r.height * 3000 >= 63.99f)
        val big = NormRect(0.1f, 0.1f, 0.9f, 0.9f)
        assertEquals(big, GeometryMath.atLeastPixels(big, 4000, 3000))
    }

    @Test
    fun affineInverseUndoesTheMap() {
        val m = Affine.translate(3.0, -2.0) * Affine.rotate(0.3) * Affine.scale(2.0, 0.5)
        val inv = m.inverse()
        val x = 7.0
        val y = -4.0
        assertEquals(x, inv.x(m.x(x, y), m.y(x, y)), 1e-9)
        assertEquals(y, inv.y(m.x(x, y), m.y(x, y)), 1e-9)
    }
}

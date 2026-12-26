package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CropPlanTest {
    @Test
    fun theCropIsTheBoxGrownByTwelvePercentOfItsSizeOnEachSide() {
        // Grid 320 over a 3200 x 3200 photo: a cell is 10 px. A box of 20 x 10 cells is 200 x 100 px.
        val c = CropPlan.around(PixelRect(100, 150, 120, 160), 320, 3200, 3200, margin = 0.12f, minSideShare = 0f)
        assertEquals(PixelRect(1000 - 24, 1500 - 12, 1200 + 24, 1600 + 12), c)
    }

    @Test
    fun theCropIsMovedToStayInsideThePhotoAndKeepsItsSize() {
        // A box at the top left corner: 400 px grown by 12% each side is 496 px, which cannot go left of 0, so it goes to 0..496.
        val c = CropPlan.around(PixelRect(0, 0, 40, 40), 320, 3200, 3200, margin = 0.12f, minSideShare = 0f)
        assertEquals(PixelRect(0, 0, 496, 496), c)
        // A box at the bottom right corner: the 200 px box is grown to 248 px and ends at the frame.
        val edge = CropPlan.around(PixelRect(300, 300, 320, 320), 320, 3200, 3200, margin = 0.12f, minSideShare = 0f)
        assertEquals(PixelRect(3200 - 248, 3200 - 248, 3200, 3200), edge)
    }

    @Test
    fun theAspectOfThePhotoIsRespectedOneAxisAtATime() {
        // A 4:3 photo: the 320 grid is stretched, so a cell is 12.5 px wide and 9.375 px tall.
        val c = CropPlan.around(PixelRect(80, 80, 160, 160), 320, 4000, 3000, margin = 0f, minSideShare = 0f)
        assertEquals(1000, c.left)
        assertEquals(2000, c.right)
        assertEquals(750, c.top)
        assertEquals(1500, c.bottom)
        // The crop is not forced square: 1000 x 750.
        assertEquals(4, c.width * 3 - c.height * 4 + 4)
    }

    @Test
    fun aTinyBoxIsGrownToTheMinimumShareOfThePhotoAboutItsCentre() {
        val c = CropPlan.around(PixelRect(150, 150, 160, 160), 320, 3200, 3200)
        assertEquals((3200 * CropPlan.MIN_SIDE_SHARE).toInt(), c.width)
        assertEquals(c.width, c.height)
        // Centred on the box (155 cells = 1550 px).
        assertEquals(1550, (c.left + c.right) / 2)
    }

    @Test
    fun aBoxThatFillsThePhotoGivesTheWholePhotoAndIsNotWorthAnotherRun() {
        val c = CropPlan.around(PixelRect(5, 5, 315, 315), 320, 1600, 1200)
        assertEquals(PixelRect(0, 0, 1600, 1200), c)
        assertFalse(CropPlan.worthIt(c, 1600, 1200))
        assertTrue(CropPlan.worthIt(PixelRect(0, 0, 800, 600), 1600, 1200))
        assertFalse("exactly the skip share is skipped", CropPlan.worthIt(PixelRect(0, 0, 1600, 960), 1600, 1200))
    }
}

class Pass2GateTest {
    private val grid = 40

    private fun block(left: Int, top: Int, right: Int, bottom: Int, g: Int = grid): BooleanArray {
        val m = BooleanArray(g * g)
        for (y in top until bottom) for (x in left until right) m[y * g + x] = true
        return m
    }

    @Test
    fun iouIsIntersectionOverUnion() {
        assertEquals(0.5f, Pass2Gate.iou(block(0, 0, 10, 10), block(0, 0, 10, 5)), 1e-6f)
        assertEquals(1f, Pass2Gate.iou(block(0, 0, 10, 10), block(0, 0, 10, 10)), 1e-6f)
        assertEquals(0f, Pass2Gate.iou(block(0, 0, 10, 10), block(20, 20, 30, 30)), 1e-6f)
        assertEquals(0f, Pass2Gate.iou(BooleanArray(4), BooleanArray(4)), 1e-6f)
    }

    @Test
    fun pass1SeenOnTheCropGridLandsWhereItShould() {
        // Photo 400 x 400, grid 40 (10 px a cell). Pass 1 picked cells x 10..20, y 10..15 (px 100..200 by 100..150). Crop = px 100..300, on a 20-cell crop grid.
        val pass1 = block(10, 10, 20, 15)
        val inCrop = Pass2Gate.pass1InCrop(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), 20)
        // Crop cell is 10 px: pass 1 covers crop cells x 0..10, y 0..5.
        assertEquals(block(0, 0, 10, 5, 20).toList(), inCrop.toList())
    }

    private fun matteOf(mask: BooleanArray) = FloatArray(mask.size) { if (mask[it]) 1f else 0f }

    @Test
    fun pass2IsAcceptedWhenItsBiggestPartMatchesPass1sPick() {
        val pass1 = block(10, 10, 20, 20)
        // Pass 2 sees nearly the same shape on its own grid: crop cells 0..10 plus a column, IoU = 100 / 110 = 0.91.
        val v = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), matteOf(block(0, 0, 11, 10, 20)), 20)
        assertTrue(v.accepted)
        assertEquals(100f / 110f, v.iou, 1e-5f)
        assertEquals(1, v.label)
    }

    @Test
    fun aSmallDistractorInTheCropDoesNotSpoilAGoodAnswer() {
        val pass1 = block(10, 10, 20, 15)
        // Pass 2: the same shape (10 x 5 crop cells) plus a small separate part: its biggest part is the match.
        val answer = BooleanArray(400)
        for (y in 0 until 5) for (x in 0 until 10) answer[y * 20 + x] = true
        answer[15 * 20 + 15] = true
        val v = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), matteOf(answer), 20)
        assertTrue(v.accepted)
        assertEquals(1f, v.iou, 1e-6f)
    }

    @Test
    fun pass2IsRefusedWhenItsBiggestPartIsSomethingElse() {
        val pass1 = block(10, 10, 20, 20)
        // The biggest part of pass 2 is a different object (crop cells 10..20 on both axes); the pick is not even in it.
        val v = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), matteOf(block(10, 10, 20, 20, 20)), 20)
        assertFalse(v.accepted)
        assertEquals(0f, v.iou, 1e-6f)
    }

    @Test
    fun theLimitIsInclusiveAtZeroPointSix() {
        val pass1 = block(10, 10, 20, 20)
        // 60 of 100 cells in common and nothing else: IoU 0.6 exactly.
        val inside = matteOf(block(0, 0, 10, 6, 20))
        val at = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), inside, 20)
        assertEquals(0.6f, at.iou, 1e-6f)
        assertTrue(at.accepted)
        val below = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), matteOf(block(0, 0, 10, 5, 20)), 20)
        assertFalse(below.accepted)
    }

    @Test
    fun aPass2AnswerWithNothingInItIsRefused() {
        val v = Pass2Gate.judge(block(10, 10, 20, 20), grid, 400, 400, PixelRect(100, 100, 300, 300), FloatArray(400), 20)
        assertFalse(v.accepted)
        assertEquals(0, v.label)
    }
}

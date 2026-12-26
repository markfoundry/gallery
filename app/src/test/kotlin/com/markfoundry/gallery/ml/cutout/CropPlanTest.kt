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

    @Test
    fun theJudgedPartIsTheOneThatOverlapsThePickNotTheCropsBiggest() {
        // A child (the pick, crop cells 0..6 by 0..10) and an adult beside it (10..20 by 0..20, the crop's biggest part), 4 cells apart.
        val pass1 = block(10, 10, 16, 20)
        val answer = BooleanArray(400)
        for (y in 0 until 10) for (x in 0 until 6) answer[y * 20 + x] = true
        for (y in 0 until 20) for (x in 10 until 20) answer[y * 20 + x] = true
        val v = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), matteOf(answer), 20)
        assertTrue("the child is the part judged", v.accepted)
        assertEquals(1f, v.iou, 1e-6f)
        assertEquals("not the adult", 1, v.label)
        assertEquals(60, v.labeling.area(v.label))
    }

    @Test
    fun aNeighbourThatTouchesThePickIsCutOffAtTheGrownPickNotBroughtIn() {
        // The pick is 6 x 10 crop cells; pass 2 has it merged with a neighbour to its right, one part 16 x 10.
        val pass1 = block(10, 10, 16, 20)
        val merged = BooleanArray(400)
        for (y in 0 until 10) for (x in 0 until 16) merged[y * 20 + x] = true
        val v = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), matteOf(merged), 20)
        // The pick grown by 2 cells reaches x < 8: the part is 8 x 10, IoU 60 / 80.
        assertEquals(60f / 80f, v.iou, 1e-5f)
        assertTrue(v.accepted)
        assertEquals(1f, v.matte[5 * 20 + 7], 0f)
        assertEquals("beyond the grown pick the neighbour is gone", 0f, v.matte[5 * 20 + 8], 0f)
        assertEquals(0f, v.matte[5 * 20 + 12], 0f)
    }

    @Test
    fun theReachIsTwoCellsOfPassOneMeasuredOnTheCropsOwnGrid() {
        // Photo 400, grid 40 (a pass-1 cell is 10 px). A crop of 200 px on 20 cells (10 px a cell): 2 cells. A crop of 100 px on 20 cells (5 px a cell): 4.
        assertEquals(2, Pass2Gate.growCells(grid, 400, 400, PixelRect(100, 100, 300, 300), 20))
        assertEquals(4, Pass2Gate.growCells(grid, 400, 400, PixelRect(100, 100, 200, 200), 20))
        // A wide crop of a tall photo: the tighter axis decides.
        assertEquals(4, Pass2Gate.growCells(grid, 400, 400, PixelRect(0, 0, 200, 100), 20))
        // The pass-1 cells in the pick of a smaller crop are twice as many crop cells: the reach follows.
        val pass1 = block(10, 10, 13, 20)
        val wide = BooleanArray(400)
        for (y in 0 until 20) for (x in 0 until 14) wide[y * 20 + x] = true
        val v = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 200, 200), matteOf(wide), 20)
        assertEquals("pick is crop cells 0..6, grown by 4", 1f, v.matte[5 * 20 + 9], 0f)
        assertEquals(0f, v.matte[5 * 20 + 10], 0f)
    }

    @Test
    fun whenTwoPartsOverlapThePickEquallyTheBiggerIsJudged() {
        // The pick is crop cells 0..6 by 0..10. Part 1 (0..2 by 0..10, 20 cells) and part 2 (3..5 by 0..15, 30 cells, 24 inside the grown pick) each overlap it by 20.
        val pass1 = block(10, 10, 16, 20)
        val answer = BooleanArray(400)
        for (y in 0 until 10) for (x in 0 until 2) answer[y * 20 + x] = true
        for (y in 0 until 15) for (x in 3 until 5) answer[y * 20 + x] = true
        val v = Pass2Gate.judge(pass1, grid, 400, 400, PixelRect(100, 100, 300, 300), matteOf(answer), 20)
        assertEquals(2, v.label)
        assertEquals("cut at the pick grown by 2 rows: 2 x 12", 24, v.labeling.area(2))
    }
}

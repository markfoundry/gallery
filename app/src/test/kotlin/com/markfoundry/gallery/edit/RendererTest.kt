package com.markfoundry.gallery.edit

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererTest {
    private val src = TestImages.scene(240, 160)
    private val frame = SourceFrame(240, 160)

    private fun stack(vararg ops: EditOp) = ops.fold(EditStack()) { s, op -> s.push(op) }.state

    /** Crop, straighten, rotate, flip, tone, colour, filter, sharpen and vignette at once. */
    private val everything = stack(
        EditOp.Crop(NormRect(0.05f, 0.1f, 0.9f, 0.95f)),
        EditOp.Straighten(7.5f),
        EditOp.Rotate(1),
        EditOp.Flip,
        EditOp.Adjust(AdjustParam.EXPOSURE, 20),
        EditOp.Adjust(AdjustParam.CONTRAST, 30),
        EditOp.Adjust(AdjustParam.HIGHLIGHTS, -40),
        EditOp.Adjust(AdjustParam.SHADOWS, 25),
        EditOp.Adjust(AdjustParam.VIBRANCE, 30),
        EditOp.Adjust(AdjustParam.WARMTH, 15),
        EditOp.Adjust(AdjustParam.SHARPEN, 60),
        EditOp.Adjust(AdjustParam.VIGNETTE, 50),
        EditOp.Filter("film", 80),
    )

    @Test
    fun noEditRendersTheSourceBitForBit() {
        val out = Renderer.render(src, Renderer.plan(EditState(), frame, src.width, src.height))
        assertArrayEquals(src.pixels, out.pixels)
    }

    @Test
    fun anyBandHeightGivesBitIdenticalPixels() {
        val plan = Renderer.plan(everything, frame, src.width, src.height)
        val whole = Renderer.render(src, plan, bandRows = plan.height)
        for (band in intArrayOf(1, 7, 16, 37)) {
            assertArrayEquals("band $band", whole.pixels, Renderer.render(src, plan, bandRows = band).pixels)
        }
    }

    @Test
    fun bandsArriveInOrderAndCoverEveryRowOnce() {
        val plan = Renderer.plan(everything, frame, src.width, src.height)
        var next = 0
        Renderer.renderBands(src, plan, 37) { _, y0, count ->
            assertEquals(next, y0)
            next += count
        }
        assertEquals(plan.height, next)
    }

    @Test
    fun previewMatchesTheExportAtFitSize() {
        val big = TestImages.scene(960, 640, seed = 5)
        val bigFrame = SourceFrame(960, 640)
        val proxy = Resample.downscale(big, 240, 160)
        val cases = listOf(
            stack(EditOp.Adjust(AdjustParam.EXPOSURE, 35), EditOp.Adjust(AdjustParam.SATURATION, 40), EditOp.Filter("dusk")),
            stack(EditOp.Crop(NormRect(0.2f, 0.1f, 0.8f, 0.7f)), EditOp.Rotate(-1), EditOp.Adjust(AdjustParam.VIGNETTE, 80)),
            stack(EditOp.Straighten(-12f), EditOp.Flip, EditOp.Filter("noir", 60), EditOp.Adjust(AdjustParam.SHADOWS, 50)),
        )
        for (state in cases) {
            val export = Renderer.render(big, Renderer.plan(state, bigFrame, big.width, big.height), bandRows = 16)
            val preview = Renderer.render(proxy, Renderer.planPreview(state, bigFrame, proxy, maxSide = 4096))
            val fitted = Resample.downscale(export, preview.width, preview.height)
            val diff = TestImages.meanDiff(fitted, preview)
            assertTrue("mean diff $diff for $state", diff < 1.5)
            assertTrue("psnr for $state", TestImages.psnr(fitted, preview) > 36)
        }
    }

    @Test
    fun sharpenParityIsLooserButClose() {
        val big = TestImages.scene(960, 640, seed = 9)
        val proxy = Resample.downscale(big, 240, 160)
        val state = stack(EditOp.Adjust(AdjustParam.SHARPEN, 70))
        val export = Renderer.render(big, Renderer.plan(state, SourceFrame(960, 640), 960, 640))
        val preview = Renderer.render(proxy, Renderer.planPreview(state, SourceFrame(960, 640), proxy, 4096))
        assertTrue(TestImages.meanDiff(Resample.downscale(export, preview.width, preview.height), preview) < 3.0)
    }

    @Test
    fun previewRespectsMaxSide() {
        val plan = Renderer.planPreview(EditState(), SourceFrame(4000, 3000), src, maxSide = 100)
        assertEquals(100, plan.width)
        assertEquals(75, plan.height)
    }

    @Test
    fun quarterTurnMovesPixelsWhereExpected() {
        val out = Renderer.render(src, Renderer.plan(stack(EditOp.Rotate(1)), frame, src.width, src.height))
        assertEquals(160, out.width)
        assertEquals(240, out.height)
        // After a clockwise turn, the source's top-left is the output's top-right.
        assertEquals(src.argb(0, 0), out.argb(159, 0))
        assertEquals(src.argb(239, 159), out.argb(0, 239))
    }

    @Test
    fun exifOrientationIsAppliedLikeAnyOtherTurn() {
        val turned = Renderer.render(src, Renderer.plan(EditState(), SourceFrame(240, 160, orientation = 6), 240, 160))
        val viaEdit = Renderer.render(src, Renderer.plan(stack(EditOp.Rotate(1)), frame, 240, 160))
        assertArrayEquals(viaEdit.pixels, turned.pixels)
    }

    @Test
    fun flipAndCropPickTheRightPixels() {
        val flipped = Renderer.render(src, Renderer.plan(stack(EditOp.Flip), frame, 240, 160))
        assertEquals(src.argb(239, 10), flipped.argb(0, 10))
        val cropped = Renderer.render(src, Renderer.plan(stack(EditOp.Crop(NormRect(0.25f, 0.5f, 0.75f, 1f))), frame, 240, 160))
        assertEquals(120, cropped.width)
        assertEquals(80, cropped.height)
        assertEquals(src.argb(60, 80), cropped.argb(0, 0))
        assertEquals(src.argb(179, 159), cropped.argb(119, 79))
    }

    @Test
    fun straightenedOutputHasNoBackgroundInTheCorners() {
        // A picture with a 1 px red border: any corner sample outside the picture would read clamped red.
        val bordered = IntRaster(200, 120, IntArray(200 * 120) { i ->
            val x = i % 200
            val y = i / 200
            if (x == 0 || y == 0 || x == 199 || y == 119) Pixels.rgb(255, 0, 0) else Pixels.rgb(0, 128, 255)
        })
        for (deg in floatArrayOf(-45f, -10f, 3.5f, 30f)) {
            val out = Renderer.render(bordered, Renderer.plan(stack(EditOp.Straighten(deg)), SourceFrame(200, 120), 200, 120))
            for ((x, y) in listOf(2 to 2, out.width - 3 to 2, 2 to out.height - 3, out.width - 3 to out.height - 3)) {
                assertTrue("deg $deg corner $x,$y", Pixels.r(out.argb(x, y)) < 100)
            }
        }
    }

    @Test
    fun vignetteDarkensCornersNotTheCentre() {
        val grey = TestImages.solid(200, 100, Pixels.rgb(160, 160, 160))
        val out = Renderer.render(grey, Renderer.plan(stack(EditOp.Adjust(AdjustParam.VIGNETTE, 100)), SourceFrame(200, 100), 200, 100))
        assertEquals(160, Pixels.r(out.argb(100, 50)))
        assertTrue(Pixels.r(out.argb(0, 0)) < 80)
    }

    @Test
    fun sharpenRaisesEdgeContrast() {
        val soft = TestImages.blur(TestImages.checker(64, 64, cell = 8), r = 1, passes = 1)
        val out = Renderer.render(soft, Renderer.plan(stack(EditOp.Adjust(AdjustParam.SHARPEN, 100)), SourceFrame(64, 64), 64, 64))
        fun spread(r: Raster): Double {
            val l = (0 until r.width * r.height).map { Pixels.luma(r.argb(it % r.width, it / r.width)).toDouble() }
            val m = l.average()
            return l.sumOf { (it - m) * (it - m) } / l.size
        }
        assertTrue(spread(out) > spread(soft) * 1.05)
    }

    @Test
    fun spillRasterRoundTripsAndRendersLikeMemory() {
        val dir = Files.createTempDirectory("spill").toFile()
        try {
            val spill = SpillRaster.create(File(dir, "s.px"), src.width, src.height) { _, _ -> }
            spill.use {
                // Written in uneven bands, as the decoder does.
                var y = 0
                while (y < src.height) {
                    val n = minOf(23, src.height - y)
                    spill.writeRows(y, src.pixels, y * src.width, n)
                    y += n
                }
                for ((x, yy) in listOf(0 to 0, 239 to 159, 100 to 50)) assertEquals(src.argb(x, yy), spill.argb(x, yy))
                val plan = Renderer.plan(everything, frame, src.width, src.height)
                assertArrayEquals(Renderer.render(src, plan).pixels, Renderer.render(spill, plan, 16).pixels)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun spillFlattensTransparencyOntoWhite() {
        val dir = Files.createTempDirectory("spill").toFile()
        try {
            SpillRaster.create(File(dir, "a.px"), 2, 1) { _, _ -> }.use { s ->
                s.writeRows(0, intArrayOf(0x00000000, 0x80FF0000.toInt()), 0, 1)
                assertEquals(Pixels.rgb(255, 255, 255), s.argb(0, 0))
                assertEquals(Pixels.rgb(255, 127, 127), s.argb(1, 0))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downscaleIsAnExactAreaAverage() {
        val two = IntRaster(4, 2, intArrayOf(
            Pixels.rgb(0, 0, 0), Pixels.rgb(100, 0, 0), Pixels.rgb(200, 0, 0), Pixels.rgb(40, 0, 0),
            Pixels.rgb(0, 0, 0), Pixels.rgb(100, 0, 0), Pixels.rgb(200, 0, 0), Pixels.rgb(40, 0, 0),
        ))
        val out = Resample.downscale(two, 2, 1)
        assertEquals(50, Pixels.r(out.argb(0, 0)))
        assertEquals(120, Pixels.r(out.argb(1, 0)))
        // Non-integer ratios keep the mean.
        val n = TestImages.noise(97, 61)
        assertEquals(TestImages.meanLuma(n), TestImages.meanLuma(Resample.downscale(n, 13, 7)), 0.6)
    }
}

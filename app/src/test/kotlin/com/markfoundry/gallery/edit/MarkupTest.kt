package com.markfoundry.gallery.edit

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkupTest {
    private val red = 0xFFE5484D.toInt()
    private val yellow = 0xFFF5D90A.toInt()
    private val grey = 0xFF808080.toInt()

    private fun line(id: Int, tool: InkTool = InkTool.PEN, color: Int = red, width: Float = 20 * Markup.UNIT, xy: FloatArray) =
        Stroke(id, tool, color, width, xy)

    private fun stack(vararg ops: EditOp) = ops.fold(EditStack()) { s, op -> s.push(op) }

    // State and history

    @Test
    fun drawEraseAndUndoBringTheStrokeBack() {
        val a = line(1, xy = floatArrayOf(0.1f, 0.1f, 0.9f, 0.9f))
        val b = line(2, xy = floatArrayOf(0.1f, 0.9f, 0.9f, 0.1f))
        val s = stack(EditOp.Draw(a), EditOp.Draw(b), EditOp.Erase(listOf(1)))
        assertEquals(listOf<Mark>(b), s.state.marks)
        // Undo puts it back in its old place in the drawing order.
        assertEquals(listOf<Mark>(a, b), s.undo().state.marks)
        assertTrue(s.state.hasPixelEdits)
        assertFalse(s.state.hasColorEdits)
    }

    @Test
    fun putTextReplacesInPlaceAndClearOnlyTouchesMarkup() {
        val t = TextMark(3, "Hi", 0.5f, 0.5f)
        val s = stack(
            EditOp.Adjust(AdjustParam.EXPOSURE, 10),
            EditOp.PutText(t),
            EditOp.Draw(line(4, xy = floatArrayOf(0.2f, 0.2f))),
            EditOp.PutText(t.copy(text = "Hello", x = 0.3f)),
        )
        assertEquals(listOf(3, 4), s.state.marks.map { it.id })
        assertEquals("Hello", (s.state.marks[0] as TextMark).text)
        val cleared = s.push(EditOp.Reset(ResetScope.MARKUP)).state
        assertEquals(emptyList<Mark>(), cleared.marks)
        assertEquals(10, cleared.adjust[AdjustParam.EXPOSURE])
    }

    @Test
    fun erasingNothingIsNotRecorded() {
        val s = stack(EditOp.Draw(line(1, xy = floatArrayOf(0.5f, 0.5f))))
        assertEquals(s, s.push(EditOp.Erase(listOf(99))))
        assertEquals(s, s.push(EditOp.Erase(emptyList())))
    }

    @Test
    fun markIdsNeverRepeatEvenAfterUndo() {
        val s = stack(EditOp.Draw(line(1, xy = floatArrayOf(0.5f, 0.5f))), EditOp.PutText(TextMark(5, "x", 0.5f, 0.5f))).undo().undo()
        assertEquals(6, s.nextMarkId())
        assertEquals(1, EditStack().nextMarkId())
    }

    // JSON

    @Test
    fun markupSurvivesJsonExactly() {
        val pressured = Stroke(7, InkTool.PEN, yellow, 12 * Markup.UNIT, floatArrayOf(0.123456f, 0.654321f, 1.1f, -0.1f), floatArrayOf(0.5f, 1.37f))
        val s = stack(
            EditOp.Draw(line(1, InkTool.HIGHLIGHTER, xy = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.45f))),
            EditOp.Draw(pressured),
            EditOp.PutText(TextMark(8, "Two\nlines", 0.25f, 0.75f, 0.08f, yellow, filled = true, angle = -90f)),
            EditOp.Erase(listOf(1)),
            EditOp.Reset(ResetScope.MARKUP),
        ).undo()
        val back = EditStack.fromJson(s.toJson())
        assertEquals(s, back)
        assertEquals(s.state, back!!.state)
        assertArrayEquals(floatArrayOf(0.5f, 1.37f), (back.state.marks.single { it.id == 7 } as Stroke).pressure, 1e-6f)
    }

    @Test
    fun markupJsonFormatIsFrozen() {
        // 0x4000 / 65535 * 1.5 - 0.25 = 0.125..., 0x8000 -> 0.5000076
        val golden = """{"v":1,"cursor":3,"ops":[
            {"op":"draw","id":1,"tool":"HIGHLIGHTER","color":-1,"w":0.01,"pts":"QACAAA=="},
            {"op":"text","id":2,"text":"Hi","x":0.5,"y":0.25,"size":0.06,"color":-16777216,"filled":true,"angle":90},
            {"op":"erase","ids":[1]}]}"""
        val s = EditStack.fromJson(golden)!!
        val t = s.state.marks.single() as TextMark
        assertEquals(TextMark(2, "Hi", 0.5f, 0.25f, 0.06f, -16777216, true, 90f), t)
        val stroke = (s.undo().state.marks.first() as Stroke)
        assertEquals(InkTool.HIGHLIGHTER, stroke.tool)
        assertEquals(0.125f, stroke.points[0], 1e-4f)
        assertEquals(0.5f, stroke.points[1], 1e-4f)
        assertEquals("QACAAA==", PointCodec.encode(stroke.points))
    }

    @Test
    fun brokenMarkupRefusesTheWholeStack() {
        assertNull(EditStack.fromJson("""{"v":1,"cursor":1,"ops":[{"op":"draw","id":1,"tool":"PEN","color":-1,"w":0.01,"pts":"%%%"}]}"""))
        assertNull(EditStack.fromJson("""{"v":1,"cursor":1,"ops":[{"op":"draw","id":1,"tool":"CRAYON","color":-1,"w":0.01,"pts":"QACAAA=="}]}"""))
        // An odd number of coordinates is not a list of points.
        assertNull(EditStack.fromJson("""{"v":1,"cursor":1,"ops":[{"op":"draw","id":1,"tool":"PEN","color":-1,"w":0.01,"pts":"QAA="}]}"""))
    }

    @Test
    fun pointCodecIsStableAndCoversStrokesThatLeaveThePicture() {
        val raw = floatArrayOf(0f, 1f, 0.33333f, -0.2f, 1.2f, 0.999f, -3f, 4f)
        val q = PointCodec.quantize(raw)
        assertArrayEquals(q, PointCodec.quantize(q), 0f)
        assertArrayEquals(q, PointCodec.decode(PointCodec.encode(raw)), 0f)
        for (i in 0 until 6) assertEquals(raw[i], q[i], 1.5f / 65535)
        // Far outside is clamped to the codec's range.
        assertEquals(-0.25f, q[6], 1e-6f)
        assertEquals(1.25f, q[7], 1e-6f)
    }

    // Geometry helpers

    @Test
    fun simplifyKeepsCornersAndDropsStraightRuns() {
        val straight = FloatArray(200) { i -> if (i % 2 == 0) i / 400f else 0.5f }
        assertEquals(4, Ink.simplify(straight, null, 1000, 1000, 0.5f).first.size)
        val corner = floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.3f, 0.1f, 0.3f, 0.2f, 0.3f, 0.3f)
        val (pts, _) = Ink.simplify(corner, floatArrayOf(1f, 1f, 1f, 1f, 1f), 1000, 1000, 0.5f)
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, 0.3f, 0.1f, 0.3f, 0.3f), pts, 0f)
    }

    @Test
    fun hitFindsTheTopmostMarkUnderTheFinger() {
        val low = line(1, width = 10 * Markup.UNIT, xy = floatArrayOf(0.1f, 0.5f, 0.9f, 0.5f))
        val high = line(2, width = 10 * Markup.UNIT, xy = floatArrayOf(0.5f, 0.1f, 0.5f, 0.9f))
        val text = TextMark(3, "x", 0.2f, 0.2f, angle = 45f)
        val marks = listOf(low, high, text)
        val half: (TextMark) -> Pair<Float, Float> = { 30f to 10f }
        assertEquals(2, Markup.hit(marks, 500f, 500f, 1000, 1000, 2f, half))
        assertEquals(1, Markup.hit(marks, 200f, 506f, 1000, 1000, 2f, half))
        assertNull(Markup.hit(marks, 200f, 520f, 1000, 1000, 2f, half))
        // The label is turned 45 degrees: a point along its long axis hits, the same distance across does not.
        assertEquals(3, Markup.hit(marks, 200f + 18f, 200f + 18f, 1000, 1000, 0f, half))
        assertNull(Markup.hit(marks, 200f + 18f, 200f - 18f, 1000, 1000, 0f, half))
    }

    @Test
    fun levelAngleMakesTextReadLevelInEveryView() {
        val frame = SourceFrame(300, 200, orientation = 6)
        for (g in listOf(Geometry(), Geometry(quarterTurns = 1), Geometry(flipH = true), Geometry(quarterTurns = 3, flipH = true, straighten = 12f))) {
            val m = GeometryMath.toOutput(frame, GeometryMath.plan(frame, g, 0.5))
            val l = Markup.labelLinear(m, Markup.levelAngle(m), 2.0)
            assertEquals("$g", 2.0, l.a, 1e-6)
            assertEquals("$g", 2.0, l.e, 1e-6)
            assertEquals("$g", 0.0, l.b, 1e-6)
            assertEquals("$g", 0.0, l.d, 1e-6)
        }
    }

    // Rendering

    private val canvas = TestImages.solid(200, 100, grey)
    private val frame = SourceFrame(200, 100)

    private fun render(state: EditState, labels: LabelRasterizer? = null, src: IntRaster = canvas, f: SourceFrame = frame, band: Int = 64) =
        Renderer.render(src, Renderer.plan(state, f, src.width, src.height, labels = labels), bandRows = band)

    @Test
    fun penDrawsItsColourAlongTheLineAndNothingElse() {
        // Width 20 units of a 100 px short side = 2 px.
        val out = render(stack(EditOp.Draw(line(1, xy = floatArrayOf(0.1f, 0.5f, 0.9f, 0.5f)))).state)
        assertEquals(red, out.argb(100, 50))
        assertEquals(grey, out.argb(100, 40))
        assertEquals(grey, out.argb(5, 50))
    }

    @Test
    fun highlighterIsFortyPercentAndDoesNotDarkenWhereItCrossesItself() {
        val w = 80 * Markup.UNIT
        val loop = floatArrayOf(0.2f, 0.5f, 0.8f, 0.5f, 0.5f, 0.2f, 0.5f, 0.8f)
        val out = render(stack(EditOp.Draw(line(1, InkTool.HIGHLIGHTER, yellow, w, loop))).state)
        val expected = Pixels.rgb(
            (128 + (Pixels.r(yellow) - 128) * 0.4f + 0.5f).toInt(),
            (128 + (Pixels.g(yellow) - 128) * 0.4f + 0.5f).toInt(),
            (128 + (Pixels.b(yellow) - 128) * 0.4f + 0.5f).toInt(),
        )
        assertEquals(expected, out.argb(60, 50))
        // (100, 50) is crossed twice: still the same single coat.
        assertEquals(expected, out.argb(100, 50))
        // Flat end: nothing a few pixels before the first point.
        assertEquals(grey, out.argb(36, 50))
    }

    @Test
    fun marksGiveBitIdenticalPixelsForAnyBandHeight() {
        val state = stack(
            EditOp.Straighten(9f),
            EditOp.Adjust(AdjustParam.SHARPEN, 50),
            EditOp.Draw(Stroke(1, InkTool.PEN, red, 15 * Markup.UNIT, floatArrayOf(0.1f, 0.1f, 0.5f, 0.9f, 0.9f, 0.2f), floatArrayOf(0.5f, 1.5f, 1f))),
            EditOp.Draw(line(2, InkTool.HIGHLIGHTER, yellow, 40 * Markup.UNIT, floatArrayOf(0.05f, 0.5f, 0.95f, 0.55f))),
            EditOp.PutText(TextMark(3, "Hi", 0.6f, 0.4f, 0.2f, angle = 30f)),
        ).state
        val src = TestImages.scene(200, 100)
        val whole = render(state, BlockLabels, src, band = 100)
        for (band in intArrayOf(1, 7, 16, 33)) assertArrayEquals("band $band", whole.pixels, render(state, BlockLabels, src, band = band).pixels)
    }

    @Test
    fun marksStayOnThePictureWhenItIsTurnedFlippedAndCropped() {
        val dot = Stroke(1, InkTool.PEN, red, 30 * Markup.UNIT, floatArrayOf(0.3f, 0.4f))
        for (ops in listOf(
            listOf<EditOp>(EditOp.Rotate(1)),
            listOf(EditOp.Flip, EditOp.Crop(NormRect(0.1f, 0.1f, 0.9f, 0.9f))),
            listOf(EditOp.Rotate(-1), EditOp.Straighten(-10f)),
        )) {
            val state = (ops + EditOp.Draw(dot)).fold(EditStack()) { s, op -> s.push(op) }.state
            val f = SourceFrame(200, 100, orientation = 8)
            val plan = Renderer.plan(state, f, 200, 100)
            val out = Renderer.render(canvas, plan)
            // Where the oriented point (0.3, 0.4) lands in this output.
            val x = plan.toOutput.x(0.3 * f.orientedWidth, 0.4 * f.orientedHeight).toInt()
            val y = plan.toOutput.y(0.3 * f.orientedWidth, 0.4 * f.orientedHeight).toInt()
            assertTrue("$ops lands at $x, $y", x in 0 until out.width && y in 0 until out.height)
            assertEquals("$ops", red, out.argb(x, y))
        }
    }

    @Test
    fun previewMatchesTheExportWithMarkup() {
        val big = TestImages.scene(960, 640, seed = 3)
        val bigFrame = SourceFrame(960, 640)
        val proxy = Resample.downscale(big, 240, 160)
        val state = stack(
            EditOp.Rotate(1),
            EditOp.Draw(line(1, width = 25 * Markup.UNIT, xy = floatArrayOf(0.1f, 0.1f, 0.5f, 0.6f, 0.9f, 0.3f))),
            EditOp.Draw(line(2, InkTool.HIGHLIGHTER, yellow, 60 * Markup.UNIT, floatArrayOf(0.1f, 0.8f, 0.9f, 0.8f))),
        ).state
        val export = Renderer.render(big, Renderer.plan(state, bigFrame, big.width, big.height), bandRows = 16)
        val preview = Renderer.render(proxy, Renderer.planPreview(state, bigFrame, proxy, maxSide = 4096))
        val fitted = Resample.downscale(export, preview.width, preview.height)
        assertTrue("psnr ${TestImages.psnr(fitted, preview)}", TestImages.psnr(fitted, preview) > 28)
    }

    @Test
    fun textIsPlacedAtItsCentreAndNeverMirrored() {
        val text = TextMark(1, "AB", 0.5f, 0.5f, 0.3f)
        for (flip in listOf(false, true)) {
            val ops = if (flip) listOf(EditOp.Flip, EditOp.PutText(text)) else listOf<EditOp>(EditOp.PutText(text))
            val out = render(ops.fold(EditStack()) { s, op -> s.push(op) }.state, HalvesLabels)
            // The fake label is red on its left half and yellow on its right, 30 px tall, 60 wide, centred.
            assertEquals("flip=$flip", red, out.argb(85, 50))
            assertEquals("flip=$flip", yellow, out.argb(115, 50))
            assertEquals("flip=$flip", grey, out.argb(100, 70))
        }
    }

    @Test
    fun textIsSkippedWithoutARasterizerAndLabelsShareOneBudget() {
        val state = stack(EditOp.PutText(TextMark(1, "a", 0.5f, 0.5f)), EditOp.PutText(TextMark(2, "b", 0.2f, 0.2f))).state
        assertArrayEquals(canvas.pixels, render(state).pixels)
        val asked = ArrayList<Int>()
        render(state, { _, px, max -> asked += max; BlockLabels.rasterize(TextMark(0, "x", 0f, 0f), px, max) })
        assertEquals(listOf(MarkPlan.LABEL_PIXEL_BUDGET / 2, MarkPlan.LABEL_PIXEL_BUDGET / 2), asked)
    }

    @Test
    fun aSmallerLabelIsScaledUpToItsSize() {
        // Asked for 30 px, drawn at 15 px: the renderer doubles it, so it still covers the same area.
        val half: LabelRasterizer = LabelRasterizer { m, px, max -> HalvesLabels.rasterize(m, px / 2, max)?.let { LabelImage(it.raster, px / 2) } }
        val out = render(stack(EditOp.PutText(TextMark(1, "AB", 0.5f, 0.5f, 0.3f))).state, half)
        assertEquals(red, out.argb(80, 50))
        assertEquals(yellow, out.argb(120, 50))
    }

    @Test
    fun anUnreadableColourIsNeverStoredTransparent() {
        assertEquals(0xFF000000.toInt(), Stroke(1, InkTool.PEN, 0, 0.01f, floatArrayOf(0f, 0f)).color)
        assertTrue(abs(Stroke(1, InkTool.PEN, red, 1f, floatArrayOf(0f, 0f)).width - Markup.MAX_WIDTH) < 1e-9)
    }

    @Test
    fun aMarkupOnlyEditStillWarnsAboutHdrAndMotion() {
        val state = stack(EditOp.Draw(line(1, xy = floatArrayOf(0.5f, 0.5f)))).state
        val notes = SaveRules.notes("image/jpeg", MediaFeatures(ultraHdr = true, motionPhoto = true), state, false, true)
        assertEquals(listOf(SaveNote.HDR_DROPPED, SaveNote.MOTION_DROPPED), notes)
        assertNotNull(state.marks.firstOrNull())
    }

    /** A solid white label, two font sizes wide and one tall. */
    private object BlockLabels : LabelRasterizer {
        override fun rasterize(mark: TextMark, fontPx: Float, maxPixels: Int): LabelImage {
            val h = maxOf(1, fontPx.toInt())
            return LabelImage(TestImages.solid(2 * h, h, -1), fontPx)
        }
    }

    /** Left half red, right half yellow: shows whether a label came out mirrored. */
    private object HalvesLabels : LabelRasterizer {
        override fun rasterize(mark: TextMark, fontPx: Float, maxPixels: Int): LabelImage {
            val h = maxOf(1, fontPx.toInt())
            val w = 2 * h
            return LabelImage(IntRaster(w, h, IntArray(w * h) { i -> if (i % w < w / 2) 0xFFE5484D.toInt() else 0xFFF5D90A.toInt() }), fontPx)
        }
    }
}

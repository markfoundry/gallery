package com.markfoundry.gallery.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EditStackTest {
    private val bright = EditOp.Adjust(AdjustParam.EXPOSURE, 24)
    private val contrast = EditOp.Adjust(AdjustParam.CONTRAST, -10)

    @Test
    fun newStackIsUnedited() {
        val s = EditStack()
        assertFalse(s.state.isEdited)
        assertFalse(s.canUndo)
        assertFalse(s.canRedo)
    }

    @Test
    fun undoAndRedoStepThroughEveryChangeInOrder() {
        val s = EditStack().push(bright).push(contrast).push(EditOp.Rotate(1))
        assertEquals(1, s.state.geometry.quarterTurns)
        val u1 = s.undo()
        assertEquals(0, u1.state.geometry.quarterTurns)
        assertEquals(-10, u1.state.adjust[AdjustParam.CONTRAST])
        val u2 = u1.undo()
        assertEquals(0, u2.state.adjust[AdjustParam.CONTRAST])
        assertEquals(24, u2.state.adjust[AdjustParam.EXPOSURE])
        val u3 = u2.undo()
        assertFalse(u3.state.isEdited)
        assertFalse(u3.canUndo)
        assertEquals(s.state, u3.redo().redo().redo().state)
    }

    @Test
    fun pushAfterUndoDropsTheRedoTail() {
        val s = EditStack().push(bright).push(contrast).undo().push(EditOp.Flip)
        assertFalse(s.canRedo)
        assertEquals(2, s.ops.size)
        assertEquals(0, s.state.adjust[AdjustParam.CONTRAST])
        assertTrue(s.state.geometry.flipH)
    }

    @Test
    fun anOpThatChangesNothingIsNotRecorded() {
        val s = EditStack().push(bright)
        assertSame(s, s.push(bright))
        assertSame(s, s.push(EditOp.Adjust(AdjustParam.CONTRAST, 0)))
    }

    @Test
    fun revertIsOneUndoableStep() {
        val s = EditStack().push(bright).push(EditOp.Filter("warm", 50)).revert()
        assertFalse(s.state.isEdited)
        assertEquals(24, s.undo().state.adjust[AdjustParam.EXPOSURE])
        assertEquals("warm", s.undo().state.filter.id)
    }

    @Test
    fun resetScopesOnlyTouchTheirTool() {
        val s = EditStack().push(bright).push(EditOp.Rotate(1)).push(EditOp.Filter("mono"))
        val geo = s.push(EditOp.Reset(ResetScope.GEOMETRY)).state
        assertEquals(Geometry(), geo.geometry)
        assertEquals(24, geo.adjust[AdjustParam.EXPOSURE])
        val adj = s.push(EditOp.Reset(ResetScope.ADJUST)).state
        assertTrue(adj.adjust.isZero)
        assertEquals(1, adj.geometry.quarterTurns)
        val fil = s.push(EditOp.Reset(ResetScope.FILTER)).state
        assertTrue(fil.filter.isNone)
        assertEquals(24, fil.adjust[AdjustParam.EXPOSURE])
    }

    @Test
    fun previewShowsAPendingSliderValueWithoutRecordingIt() {
        val s = EditStack().push(bright)
        val p = s.preview(EditOp.Adjust(AdjustParam.EXPOSURE, 60))
        assertEquals(60, p[AdjustParam.EXPOSURE])
        assertEquals(24, s.state.adjust[AdjustParam.EXPOSURE])
        assertEquals(s.state, s.preview(null))
    }

    private operator fun EditState.get(p: AdjustParam) = adjust[p]

    @Test
    fun valuesAreClampedToTheirRanges() {
        val s = EditStack()
            .push(EditOp.Adjust(AdjustParam.EXPOSURE, 400))
            .push(EditOp.Adjust(AdjustParam.SHARPEN, -20))
            .push(EditOp.Straighten(80f))
            .push(EditOp.Filter("vivid", 140))
        assertEquals(100, s.state.adjust[AdjustParam.EXPOSURE])
        assertEquals(0, s.state.adjust[AdjustParam.SHARPEN])
        assertEquals(45f, s.state.geometry.straighten)
        assertEquals(100, s.state.filter.intensity)
    }

    @Test
    fun rotatingTurnsTheCropAndItsAspectWithThePicture() {
        val crop = NormRect(0.1f, 0.2f, 0.5f, 0.9f)
        val s = EditStack().push(EditOp.Crop(crop, Aspect.R4_3)).push(EditOp.Rotate(1))
        val g = s.state.geometry
        assertEquals(NormRect(0.1f, 0.1f, 0.8f, 0.5f), g.crop.rounded())
        assertEquals(Aspect.R3_4, g.aspect)
        // Four turns are the identity again.
        val back = s.push(EditOp.Rotate(1)).push(EditOp.Rotate(1)).push(EditOp.Rotate(1)).state.geometry
        assertEquals(crop, back.crop.rounded())
        assertEquals(0, back.quarterTurns)
    }

    @Test
    fun rotateLeftIsThreeClockwiseTurns() {
        assertEquals(3, EditStack().push(EditOp.Rotate(-1)).state.geometry.quarterTurns)
    }

    @Test
    fun flipMirrorsTheCropAndTheStraightenAngle() {
        val s = EditStack().push(EditOp.Crop(NormRect(0.1f, 0f, 0.4f, 1f))).push(EditOp.Straighten(5f)).push(EditOp.Flip)
        val g = s.state.geometry
        assertEquals(NormRect(0.6f, 0f, 0.9f, 1f), g.crop.rounded())
        assertEquals(-5f, g.straighten)
        assertTrue(g.flipH)
        // Flipping twice is the identity.
        assertEquals(Geometry(crop = NormRect(0.1f, 0f, 0.4f, 1f), straighten = 5f), s.push(EditOp.Flip).state.geometry.let { it.copy(crop = it.crop.rounded()) })
    }

    @Test
    fun flipAfterAQuarterTurnStaysAMirrorInTheView() {
        // Stored as (flip, q) -> (!flip, -q): a view mirror after one clockwise turn is flip + three turns.
        val g = EditStack().push(EditOp.Rotate(1)).push(EditOp.Flip).state.geometry
        assertTrue(g.flipH)
        assertEquals(3, g.quarterTurns)
    }

    @Test
    fun autoSetsItsFourControlsAndOffClearsThem() {
        val values = Adjustments().with(AdjustParam.EXPOSURE, 30).with(AdjustParam.CONTRAST, 12).with(AdjustParam.SHADOWS, 20)
        val on = EditStack().push(EditOp.Adjust(AdjustParam.SATURATION, 15)).push(EditOp.Auto(true, values))
        assertTrue(on.state.autoOn)
        assertEquals(30, on.state.adjust[AdjustParam.EXPOSURE])
        assertEquals(20, on.state.adjust[AdjustParam.SHADOWS])
        // A manual change keeps Auto on.
        val tweaked = on.push(EditOp.Adjust(AdjustParam.EXPOSURE, 10))
        assertTrue(tweaked.state.autoOn)
        val off = tweaked.push(EditOp.Auto(false))
        assertFalse(off.state.autoOn)
        assertEquals(0, off.state.adjust[AdjustParam.EXPOSURE])
        assertEquals(15, off.state.adjust[AdjustParam.SATURATION])
    }

    @Test
    fun cropIsClampedToTheFrameWithAMinimumSize() {
        val s = EditStack().push(EditOp.Crop(NormRect(-0.5f, 0.5f, 1.5f, 0.5f)))
        val c = s.state.geometry.crop
        assertEquals(0f, c.left)
        assertEquals(1f, c.right)
        assertTrue(c.height >= NormRect.MIN - 1e-6f)
    }

    @Test
    fun colorEditsAreToldApartFromGeometry() {
        assertFalse(EditStack().push(EditOp.Rotate(1)).push(EditOp.Crop(NormRect(0f, 0f, 0.5f, 0.5f))).state.hasColorEdits)
        assertTrue(EditStack().push(bright).state.hasColorEdits)
        assertTrue(EditStack().push(EditOp.Filter("mono")).state.hasColorEdits)
        assertFalse(EditStack().push(EditOp.Filter("mono", 0)).state.hasColorEdits)
    }

    @Test
    fun jsonRoundTripKeepsOpsAndCursor() {
        val s = EditStack()
            .push(EditOp.Crop(NormRect(0.1f, 0.2f, 0.9f, 0.8f), Aspect.R16_9))
            .push(EditOp.Straighten(-3.5f))
            .push(EditOp.Rotate(-1))
            .push(EditOp.Flip)
            .push(bright)
            .push(EditOp.Auto(true, Adjustments().with(AdjustParam.CONTRAST, 20)))
            .push(EditOp.Filter("dusk", 55))
            .push(EditOp.Reset(ResetScope.FILTER))
            .undo()
        val back = EditStack.fromJson(s.toJson())
        assertEquals(s, back)
        assertEquals(s.state, back!!.state)
        assertTrue(back.canRedo)
    }

    @Test
    fun jsonFormatIsFrozenAtVersionOne() {
        val golden = """{"v":1,"cursor":2,"ops":[{"op":"adjust","param":"exposure","value":24},{"op":"rotate","turns":1}]}"""
        val s = EditStack.fromJson(golden)!!
        assertEquals(24, s.state.adjust[AdjustParam.EXPOSURE])
        assertEquals(1, s.state.geometry.quarterTurns)
        // Key order is the JSON library's business; the content is frozen.
        assertTrue(sameJson(org.json.JSONObject(golden), org.json.JSONObject(EditStack().push(bright).push(EditOp.Rotate(1)).toJson())))
    }

    @Test
    fun unknownVersionsAndGarbageAreRefused() {
        assertNull(EditStack.fromJson("""{"v":2,"cursor":0,"ops":[]}"""))
        assertNull(EditStack.fromJson("""{"cursor":0,"ops":[]}"""))
        assertNull(EditStack.fromJson("""{"v":1,"cursor":0,"ops":[{"op":"lasers"}]}"""))
        assertNull(EditStack.fromJson("""{"v":1,"cursor":5,"ops":[]}"""))
        assertNull(EditStack.fromJson("not json"))
        assertNull(EditStack.fromJson(null))
    }

    /** Structural JSON equality using only the API android.jar has (tests compile against it). */
    private fun sameJson(a: Any?, b: Any?): Boolean = when {
        a is org.json.JSONObject && b is org.json.JSONObject ->
            a.length() == b.length() && a.keys().asSequence().all { b.has(it) && sameJson(a.get(it), b.get(it)) }
        a is org.json.JSONArray && b is org.json.JSONArray -> a.length() == b.length() && (0 until a.length()).all { sameJson(a.get(it), b.get(it)) }
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a == b
    }

    private fun NormRect.rounded(): NormRect {
        fun r(v: Float) = Math.round(v * 1000) / 1000f
        return NormRect(r(left), r(top), r(right), r(bottom))
    }
}

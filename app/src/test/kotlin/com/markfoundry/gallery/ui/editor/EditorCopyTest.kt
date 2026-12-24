package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.edit.AdjustParam
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditStack
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.Filters
import com.markfoundry.gallery.edit.InkTool
import com.markfoundry.gallery.edit.Stroke
import com.markfoundry.gallery.ui.theme.AccentSeeds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorCopyTest {
    @Test
    fun labelsMatchTheDesignCopy() {
        assertEquals("Brightness +24", EditorCopy.adjustValue(AdjustParam.EXPOSURE, 24))
        assertEquals("plus 24", EditorCopy.adjustState(24))
        assertEquals("-3.5 deg", EditorCopy.degrees(-3.5f))
        assertEquals("0 deg", EditorCopy.degrees(0f))
        assertEquals("minus 3.5 degrees", EditorCopy.degreesState(-3.5f))
        assertEquals("Warm 70", EditorCopy.filterValue(Filters.byId("warm"), 70))
        assertEquals("Warm, filter, selected", EditorCopy.filterSpoken(Filters.byId("warm"), true))
        assertEquals("Intensity, 70 percent", EditorCopy.intensitySpoken(70))
        assertEquals("2 of 4", EditorCopy.tabPosition(EditorTool.ADJUST))
        assertEquals(listOf("Crop", "Adjust", "Filters", "Markup"), EditorTool.entries.map { it.label })
        assertEquals(listOf("Pen", "Highlighter", "Text", "Eraser"), MarkupMode.entries.map { it.label })
    }

    @Test
    fun theAdjustChipsAreTheDesignsNineInOrder() {
        assertEquals(
            listOf("Brightness", "Contrast", "Highlights", "Shadows", "Saturation", "Warmth", "Tint", "Sharpen", "Vignette"),
            EditorCopy.adjustChips.map { it.label },
        )
    }

    @Test
    fun theSevenInkColoursAreTheDesignsAndAllOpaque() {
        assertEquals(
            listOf(0xFFFFFFFF, 0xFF000000, 0xFFE5484D, 0xFFF5D90A, 0xFF30A46C, 0xFF3E63DD, 0xFFCC4A1E).map { it.toInt() },
            EditorCopy.inkColours.map { it.argb },
        )
    }

    @Test
    fun resetIsOfferedOnlyWhenTheToolHasChanges() {
        val none = EditState()
        assertTrue(EditorTool.entries.none { toolChanged(it, none) })
        val s = listOf(
            EditOp.Straighten(2f),
            EditOp.Adjust(AdjustParam.TINT, 5),
            EditOp.Filter("mono"),
            EditOp.Draw(Stroke(1, InkTool.PEN, -1, 0.01f, floatArrayOf(0.5f, 0.5f))),
        ).fold(EditStack()) { st, op -> st.push(op) }.state
        assertTrue(EditorTool.entries.all { toolChanged(it, s) })
        assertFalse(toolChanged(EditorTool.ADJUST, s.copy(adjust = none.adjust)))
    }

    @Test
    fun aLightSchemeIsMatchedToItsAccent() {
        assertEquals(5, EditorSchemes.accentForLightPrimary(AccentSeeds[5].lightPrimary))
        assertEquals(0, EditorSchemes.accentForLightPrimary(AccentSeeds[0].lightPrimary))
        assertNull(EditorSchemes.accentForLightPrimary(0xFF123456.toInt()))
    }
}

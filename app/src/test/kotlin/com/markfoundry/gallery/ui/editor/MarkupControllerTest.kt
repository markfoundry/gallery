package com.markfoundry.gallery.ui.editor

import androidx.compose.ui.geometry.Offset
import com.markfoundry.gallery.edit.Affine
import com.markfoundry.gallery.edit.EditStack
import com.markfoundry.gallery.edit.EditState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkupControllerTest {
    private var stack = EditStack()
    private val c = MarkupController(
        push = { stack = stack.push(it) },
        setPending = {},
        nextId = { stack.nextMarkId() },
        marks = { stack.state.marks },
    )
    private val view = CanvasView(1000f, 1000f, 1000, 1000)
    private val m = MarkMapping(view, Affine.IDENTITY, 1000, 1000, 1000)

    private fun down(at: Offset, map: MarkMapping = m) = c.handle(CanvasEvent.Down(at, false, 1f), map)
    private fun move(from: Offset, to: Offset) = c.handle(CanvasEvent.Move(to, 1f, true, to - from), m)

    private fun drawLine() {
        down(Offset(100f, 100f))
        move(Offset(100f, 100f), Offset(300f, 300f))
        c.handle(CanvasEvent.Up(Offset(300f, 300f), true, Offset(200f, 200f)), m)
    }

    @Test
    fun aLineWaitsForThePreviewThatHasIt() {
        drawLine()
        assertEquals(1, stack.state.marks.size)
        assertEquals(1, c.awaiting.size)
        // A render started before the line does not clear it.
        c.rendered(EditState())
        assertEquals(1, c.awaiting.size)
        c.rendered(stack.state)
        assertTrue(c.awaiting.isEmpty())
    }

    @Test
    fun anUndoneLineLeavesNoGhost() {
        drawLine()
        stack = stack.undo()
        // The render that would have shown it was cancelled; the next one is of the undone state.
        c.rendered(stack.state)
        assertTrue(c.awaiting.isEmpty())
    }

    @Test
    fun aSecondFingerDropsTheLine() {
        down(Offset(100f, 100f))
        move(Offset(100f, 100f), Offset(300f, 300f))
        c.handle(CanvasEvent.Cancel, m)
        c.handle(CanvasEvent.Transform(Offset(200f, 200f), 1.2f, Offset.Zero), m)
        c.handle(CanvasEvent.End, m)
        assertTrue(stack.state.marks.isEmpty())
        assertTrue(c.awaiting.isEmpty())
    }

    @Test
    fun talkBackMovesALabelTheWayTheScreenShowsIt() {
        // The photo is mirrored: screen right is the picture's left.
        val flipped = MarkMapping(view, Affine(-1.0, 0.0, 1000.0, 0.0, 1.0, 0.0), 1000, 1000, 1000)
        c.mode = MarkupMode.TEXT
        down(Offset(500f, 500f), flipped)
        c.handle(CanvasEvent.Up(Offset(500f, 500f), false, Offset.Zero), flipped)
        val before = c.draft!!
        c.nudge(flipped, 50f, 0f)
        assertEquals(before.x - 0.05f, c.draft!!.x, 1e-4f)
        assertEquals(before.y, c.draft!!.y, 1e-4f)
    }
}

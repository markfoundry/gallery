package com.markfoundry.gallery.ui.viewer.lift

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.viewer.ZoomState
import kotlin.math.roundToInt

/** The words of the lift's row, for the eye and for a screen reader. */
internal object LiftText {
    const val COPY = "Copy"
    const val SHARE = "Share"
    const val SAVE = "Save"
    const val EDIT = "Edit"
    const val COPY_HINT = "Copy this subject to the clipboard"
    const val SHARE_HINT = "Share this subject as a PNG with a see-through background"
    const val SAVE_HINT = "Save this subject as a new PNG copy. The original is not changed"
    const val EDIT_HINT = "Edit this subject in Cut out"
    const val LIFT_ACTION = "Lift subject"
    const val LIFTED = "Subject lifted"
}

/**
 * Copy, Share, Save and Edit for the lifted subject, floating by it: under it when there is room, else above it, kept inside the
 * screen and clear of the bars ([LiftGeometry.rowOrigin]). It is placed in screen pixels from the subject's box through the photo's
 * zoom and pan, at layout time, so a changing zoom does not recompose it. Black on the photo like the viewer's chips (dotted in Dot).
 */
@Composable
internal fun LiftActions(lift: SubjectLift, currentId: Long, zoom: ZoomState?, topInsetPx: () -> Float, bottomInsetPx: () -> Float, modifier: Modifier = Modifier) {
    // Only on the page the lift was made on: a photo that took its place under the pager (after a Trash or a move) gets no row.
    val lifted = (lift.phase as? LiftPhase.Lifted<LiftArt>)?.takeIf { it.item.id == currentId }
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val margin = with(density) { Spacing.m.toPx() }
    val gap = with(density) { Spacing.sm.toPx() }
    AnimatedVisibility(
        visible = lifted != null && zoom != null && !lift.leaving,
        enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = 0.92f),
        exit = fadeOut(motion.effectsFast()),
        modifier = modifier.fillMaxSize(),
    ) {
        val art = lifted?.art
        if (art != null && zoom != null) {
            Box(
                Modifier.fillMaxSize().layout { measurable, constraints ->
                    val row = measurable.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight))
                    val c = zoom.container
                    val content = zoom.content
                    val box = art.box
                    fun at(x: Int, y: Int) = LiftGeometry.toScreen(
                        x.toFloat() / art.previewW, y.toFloat() / art.previewH, c.width, c.height, content.width, content.height,
                        zoom.scale, zoom.offset.x, zoom.offset.y,
                    )
                    val topLeft = at(box.left, box.top)
                    val bottomRight = at(box.right, box.bottom)
                    val origin = LiftGeometry.rowOrigin(
                        LiftBox(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y),
                        row.width.toFloat(), row.height.toFloat(), constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(),
                        margin, gap, topInsetPx(), bottomInsetPx(),
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) { row.place(origin.x.roundToInt(), origin.y.roundToInt()) }
                },
            ) {
                ActionRow(lift)
            }
        }
    }
}

@Composable
private fun ActionRow(lift: SubjectLift) {
    val dot = LocalUiStyle.current.isDot
    val busy = lift.working != null
    Row(
        Modifier
            .then(
                if (dot) Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape).dottedBorder(Color.White, CircleShape)
                else Modifier.background(Color.Black.copy(alpha = 0.62f), CircleShape),
            )
            .padding(horizontal = Spacing.xs)
            .semantics { contentDescription = LiftText.LIFTED },
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowAction(Icons.Outlined.ContentCopy, LiftText.COPY, LiftText.COPY_HINT, working = lift.working == LiftJob.COPY, enabled = !busy, onClick = lift::copy)
        RowAction(Icons.Outlined.Share, LiftText.SHARE, LiftText.SHARE_HINT, working = lift.working == LiftJob.SHARE, enabled = !busy, onClick = lift::share)
        RowAction(Icons.Outlined.Download, LiftText.SAVE, LiftText.SAVE_HINT, working = lift.working == LiftJob.SAVE, enabled = !busy, onClick = lift::save)
        RowAction(Icons.Outlined.Edit, LiftText.EDIT, LiftText.EDIT_HINT, working = false, enabled = !busy, onClick = lift::edit)
    }
}

@Composable
private fun RowAction(icon: ImageVector, label: String, hint: String, working: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val content = if (enabled || working) Color.White else Color.White.copy(alpha = 0.5f)
    Column(
        Modifier
            .widthIn(min = ACTION_MIN_WIDTH)
            .minimumInteractiveComponentSize()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = hint; role = Role.Button }
            .padding(vertical = Spacing.xs, horizontal = Spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (working) {
            CircularProgressIndicator(Modifier.size(Spacing.icon), color = Color.White, strokeWidth = ViewerSizes.motionRingStroke)
        } else {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(Spacing.icon))
        }
        Text(dotCase(label), style = MaterialTheme.typography.labelSmall, color = content, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
    }
}

private val ACTION_MIN_WIDTH: Dp = Spacing.xxl + Spacing.xs

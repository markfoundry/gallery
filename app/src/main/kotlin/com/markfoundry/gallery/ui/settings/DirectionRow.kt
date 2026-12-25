package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.ChoiceSetting
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.settings.Option
import com.markfoundry.gallery.settings.SettingsIndex
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/**
 * Settings > Grid, "Scroll direction": two cards side by side, each a small drawing of the grid that way, its name and
 * one line on what it does (the line follows the sort, see [SettingsIndex.directionLine]). Each card is a radio
 * button; picking one ticks, tints the card and settles its drawing into place. Long press resets, like every row.
 */
@Composable
internal fun DirectionRow(setting: ChoiceSetting<GridDirection>, s: AppSettings, env: RowEnv, shape: Shape) {
    val current = setting.get(s)
    val haptics = LocalHaptics.current
    var menu by remember { mutableStateOf(false) }
    Box {
        RowSurface(shape, highlight = env.highlight, enabled = env.enabled, onLongClick = { menu = true }) {
            Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)) {
                Text(setting.title, style = MaterialTheme.typography.bodyLarge)
                env.supporting(null)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(
                    Modifier
                        .padding(top = Spacing.s)
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .selectableGroup()
                        .semantics { contentDescription = setting.title },
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    for (option in setting.options) {
                        DirectionCard(
                            option = option,
                            line = SettingsIndex.directionLine(option.value, s.sortKey, s.sortDescending),
                            selected = option.value == current,
                            enabled = env.enabled,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        ) {
                            if (option.value != current) {
                                haptics.perform(HapticFeedbackType.SegmentTick)
                                env.onChange(SettingsIndex.change(setting, option.value))
                            }
                        }
                    }
                }
            }
        }
        ResetMenu(menu, setting.isChanged(s), { menu = false }) { env.onReset(setting) }
    }
}

@Composable
private fun DirectionCard(
    option: Option<GridDirection>,
    line: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    // Dot: an outlined card, picked by inversion (secondaryContainer is white on black), so the drawing, the arrow and
    // the tick take the content colour of that container: `primary` is the same white and would vanish on it.
    val dot = LocalUiStyle.current.isDot
    val container by animateColorAsState(
        if (selected) c.secondaryContainer else if (dot) Color.Transparent else c.surfaceContainerHigh,
        motion.effects(),
        label = "dirCard",
    )
    val title by animateColorAsState(if (selected) c.onSecondaryContainer else c.onSurface, motion.effects(), label = "dirTitle")
    val body by animateColorAsState(if (selected) c.onSecondaryContainer else c.onSurfaceVariant, motion.effects(), label = "dirBody")
    val tint by animateColorAsState(if (selected) (if (dot) c.onSecondaryContainer else c.primary) else c.outline, motion.effects(), label = "dirTint")
    val frame = if (dot && selected) c.onSecondaryContainer.copy(alpha = DOT_FRAME_ALPHA) else c.outlineVariant
    // The drawing settles half a row into place when its card is picked (a snap under reduced motion).
    val settle = remember { Animatable(0f) }
    LaunchedEffect(selected) {
        if (selected) {
            settle.snapTo(1f)
            settle.animateTo(0f, motion.spatial())
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val shape = containerShape(GalleryShape.m)
    Column(
        modifier
            .then(if (dot) Modifier else Modifier.pressScale(interaction))
            .clip(shape)
            .background(container)
            .dotOutlined(shape)
            .selectable(selected = selected, enabled = enabled, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(Spacing.sm),
    ) {
        Canvas(Modifier.fillMaxWidth().height(PREVIEW_HEIGHT)) {
            drawDirectionPreview(option.value, tint, frame, settle.value)
        }
        // The row keeps the tick's height either way, so both cards' text lines up.
        Row(Modifier.padding(top = Spacing.s).heightIn(min = TICK), verticalAlignment = Alignment.CenterVertically) {
            Text(option.label, style = MaterialTheme.typography.titleSmall, color = title, modifier = Modifier.weight(1f))
            AnimatedVisibility(
                selected,
                enter = scaleIn(motion.spatialFast(), initialScale = 0.5f) + fadeIn(motion.effects()),
                exit = scaleOut(motion.spatialFast(), targetScale = 0.5f) + fadeOut(motion.effects()),
            ) {
                Icon(if (dot) Icons.Outlined.CheckCircle else Icons.Filled.CheckCircle, contentDescription = null, tint = if (dot) title else c.primary, modifier = Modifier.size(TICK))
            }
        }
        Text(line, style = MaterialTheme.typography.bodySmall, color = body, modifier = Modifier.padding(top = Spacing.xs / 2))
    }
}

private val PREVIEW_HEIGHT = Spacing.xxl + Spacing.m

/** Dot: the phone frame on a selected (inverted) card, in its content colour at half strength. */
private const val DOT_FRAME_ALPHA = 0.5f
private val TICK = Spacing.m + Spacing.xs

/**
 * A phone outline with a little grid in it: the newest tiles strongest, fading with age, the bar's pill at the bottom,
 * and an arrow beside it pointing the way to older photos. TOP_DOWN has the newest at the top left; BOTTOM_UP has them
 * at the bottom, the last row part-filled next to the pill, as on iPhone. [settle] (1 to 0) slides the tiles from half a
 * row towards the start edge into place.
 */
private fun DrawScope.drawDirectionPreview(direction: GridDirection, tint: Color, frame: Color, settle: Float) {
    val bottomUp = direction == GridDirection.BOTTOM_UP
    val h = size.height
    val w = h * 0.62f
    val left = (size.width - w) / 2f
    val stroke = 1.dp.toPx()
    drawRoundRect(frame, Offset(left, 0f), Size(w, h), CornerRadius(w * 0.18f), style = Stroke(stroke))

    val pad = w * 0.12f
    val gap = w * 0.05f
    val cols = 3
    val tile = (w - pad * 2 - gap * (cols - 1)) / cols
    val pillH = h * 0.07f
    val pillTop = h - pad - pillH
    val gridTop = pad
    val gridBottom = pillTop - gap * 2
    val rows = ((gridBottom - gridTop + gap) / (tile + gap)).toInt().coerceAtLeast(2)
    val count = rows * cols - 1
    val step = tile + gap
    // Tiles grow from the start edge: the top for TOP_DOWN, the bottom (above the pill) for BOTTOM_UP.
    val originY = if (bottomUp) gridBottom - rows * step + gap else gridTop
    val shift = settle * step / 2f * if (bottomUp) 1f else -1f
    clipRect(left + stroke, gridTop, left + w - stroke, gridBottom) {
        for (k in 0 until count) {
            val row = k / cols
            val col = k % cols
            // Reading order is newest first top-down, oldest first bottom-up.
            val age = if (count <= 1) 0f else (if (bottomUp) count - 1 - k else k).toFloat() / (count - 1)
            drawRoundRect(
                tint.copy(alpha = tint.alpha * (1f - age * 0.75f)),
                Offset(left + pad + col * step, originY + row * step + shift),
                Size(tile, tile),
                CornerRadius(tile * 0.22f),
            )
        }
    }
    drawRoundRect(frame, Offset(left + w * 0.28f, pillTop), Size(w * 0.44f, pillH), CornerRadius(pillH / 2f))

    // The way to older photos: down for TOP_DOWN, up for BOTTOM_UP.
    val x = left + w + gap * 3
    val top = h * 0.22f
    val bottom = h * 0.78f
    val head = w * 0.1f
    val tip = if (bottomUp) top else bottom
    val back = if (bottomUp) head else -head
    val arrow = tint.copy(alpha = tint.alpha * 0.8f)
    drawLine(arrow, Offset(x, top), Offset(x, bottom), strokeWidth = stroke * 1.5f, cap = StrokeCap.Round)
    val path = Path().apply {
        moveTo(x - head, tip + back)
        lineTo(x, tip)
        lineTo(x + head, tip + back)
    }
    drawPath(path, arrow, style = Stroke(stroke * 1.5f, cap = StrokeCap.Round))
}

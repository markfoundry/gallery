package com.markfoundry.gallery.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import com.markfoundry.gallery.edit.AdjustParam
import com.markfoundry.gallery.edit.AutoAdjust
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.Raster
import com.markfoundry.gallery.ui.theme.Spacing
import kotlin.math.roundToInt

/**
 * Adjust (5.13): one control at a time. The value label and the ruler above a scrolling chip row: "Auto" (a toggle
 * that sets Brightness, Contrast, Highlights and Shadows from the histogram of [raster]) and the nine controls. A chip
 * whose control is not 0 shows a dot; long press resets it; double tap on the ruler resets the current one.
 */
@Composable
internal fun AdjustControls(
    state: EditState,
    raster: Raster,
    param: AdjustParam,
    onParam: (AdjustParam) -> Unit,
    onPending: (EditOp) -> Unit,
    onPush: (EditOp) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val value = state.adjust[param]
    Column(modifier.controlsWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        ValueLabel(param.label, RulerMath.signed(value.toFloat()), active = value != 0)
        RulerSlider(
            value = value.toFloat(),
            spec = if (param.min < 0) RulerSpec.Signed else RulerSpec.Positive,
            unit = EditorMetrics.rulerAdjustUnit,
            label = param.label,
            spoken = { EditorCopy.adjustState(it.roundToInt()) },
            onChange = { onPending(EditOp.Adjust(param, it.roundToInt())) },
            onCommit = { onPush(EditOp.Adjust(param, it.roundToInt())) },
            enabled = enabled,
            modifier = Modifier.padding(horizontal = Spacing.m),
        )
        ChipRow {
            EditorChip(
                EditorCopy.AUTO,
                selected = state.autoOn,
                role = Role.Switch,
                leadingIcon = Icons.Outlined.AutoAwesome,
                enabled = enabled,
                onClick = {
                    onPush(if (state.autoOn) EditOp.Auto(false) else EditOp.Auto(true, AutoAdjust.compute(AutoAdjust.histogram(raster))))
                },
            )
            for (p in EditorCopy.adjustChips) {
                EditorChip(
                    p.label,
                    selected = p == param,
                    dot = state.adjust[p] != 0,
                    enabled = enabled,
                    onClick = { onParam(p) },
                    onLongClick = { if (state.adjust[p] != 0) onPush(EditOp.Adjust(p, 0)) },
                )
            }
        }
    }
}

/** A horizontally scrolling row of chips with the screen margin at both ends. */
@Composable
internal fun ChipRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(PaddingValues(horizontal = Spacing.m)),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

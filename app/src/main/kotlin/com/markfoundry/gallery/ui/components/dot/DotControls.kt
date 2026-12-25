package com.markfoundry.gallery.ui.components.dot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ChipColors
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import androidx.compose.material3.AssistChip as M3AssistChip
import androidx.compose.material3.Checkbox as M3Checkbox
import androidx.compose.material3.FilledTonalButton as M3FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton as M3FilledTonalIconButton
import androidx.compose.material3.FilterChip as M3FilterChip
import androidx.compose.material3.InputChip as M3InputChip
import androidx.compose.material3.OutlinedIconButton as M3OutlinedIconButton
import androidx.compose.material3.RadioButton as M3RadioButton
import androidx.compose.material3.Slider as M3Slider
import androidx.compose.material3.Switch as M3Switch

/*
 * Drop-in Dot forms of Material's controls (DESIGN-DOT 5: switch, slider, chips, check marks). Same names, parameters
 * and Material defaults; Standard calls Material with what it was given. Under Dot only the defaults change: a slider's
 * track is `surfaceContainerHigh` (Material's `secondaryContainer` is white in Dot, the same as the filled part), a
 * switch's off track is an outline, chips are capsules with a 1 dp `outline` border and no check icon, a checkbox is
 * the round check of the grid. A caller's own colours still win.
 */

/** The Dot slider colours: white thumb and filled part, the unfilled part on `surfaceContainerHigh` (DESIGN-DOT 3.1). */
@Composable
fun dotSliderColors(): SliderColors {
    val scheme = MaterialTheme.colorScheme
    return SliderDefaults.colors(
        inactiveTrackColor = scheme.surfaceContainerHigh,
        inactiveTickColor = scheme.onSurfaceVariant,
        activeTickColor = scheme.onPrimary,
    )
}

@Composable
private fun sliderColors(colors: SliderColors?): SliderColors = colors ?: if (LocalUiStyle.current.isDot) dotSliderColors() else SliderDefaults.colors()

/** Material's value Slider; under Dot with [dotSliderColors] unless [colors] are given. */
@Composable
fun Slider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    M3Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = sliderColors(colors),
        interactionSource = interactionSource ?: remember { MutableInteractionSource() },
    )
}

/**
 * Material's [SliderState] Slider; under Dot with [dotSliderColors] unless [colors] are given. [thumb] and [track] left
 * null are Material's own (they are not re-created here, so Standard draws exactly what Material draws).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Slider(
    state: SliderState,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    colors: SliderColors? = null,
    interactionSource: MutableInteractionSource? = null,
    thumb: (@Composable (SliderState) -> Unit)? = null,
    track: (@Composable (SliderState) -> Unit)? = null,
) {
    val c = sliderColors(colors)
    val source = interactionSource ?: remember { MutableInteractionSource() }
    when {
        thumb == null && track == null -> M3Slider(state, onValueChange, modifier, enabled, onValueChangeFinished, c, source)
        thumb == null -> M3Slider(state, onValueChange, modifier, enabled, onValueChangeFinished, c, source, track = track!!)
        track == null -> M3Slider(state, onValueChange, modifier, enabled, onValueChangeFinished, c, source, thumb = thumb)
        else -> M3Slider(state, onValueChange, modifier, enabled, onValueChangeFinished, c, source, thumb, track)
    }
}

/** Material's Switch; under Dot the off track is an outline, not a fill (the thumb is already a dot). */
@Composable
fun Switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    thumbContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: SwitchColors? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    val c = colors ?: if (LocalUiStyle.current.isDot) SwitchDefaults.colors(uncheckedTrackColor = Color.Transparent) else SwitchDefaults.colors()
    M3Switch(checked, onCheckedChange, modifier, thumbContent, enabled, c, interactionSource)
}

/**
 * Material's Checkbox; under Dot the round check of the grid's tiles (DESIGN-DOT 5): a filled `onSurface` circle with a
 * surface-colour tick when on, an 18 dp dotted ring when off. 48 dp to touch, a checkbox to TalkBack either way.
 */
@Composable
fun Checkbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: CheckboxColors? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    if (!LocalUiStyle.current.isDot) {
        M3Checkbox(checked, onCheckedChange, modifier, enabled, colors ?: CheckboxDefaults.colors(), interactionSource)
        return
    }
    val scheme = MaterialTheme.colorScheme
    val toggle = if (onCheckedChange != null) {
        Modifier.toggleable(checked, interactionSource, androidx.compose.material3.ripple(bounded = false), enabled, Role.Checkbox, onCheckedChange)
    } else {
        Modifier
    }
    Box(
        modifier
            .then(if (onCheckedChange != null) Modifier.minimumInteractiveComponentSize() else Modifier)
            .then(toggle)
            .alpha(if (enabled) 1f else DISABLED_ALPHA),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Box(Modifier.size(DotSizes.check).background(scheme.onSurface, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Check, contentDescription = null, tint = scheme.surface, modifier = Modifier.size(DotSizes.checkTick))
            }
        } else {
            Box(Modifier.size(DotSizes.checkRing).dottedBorder(scheme.outline, CircleShape))
        }
    }
}

private const val DISABLED_ALPHA = 0.38f

/** Material's RadioButton. Already round and black and white under Dot; here so every control has one place to change. */
@Composable
fun RadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: RadioButtonColors? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    M3RadioButton(selected, onClick, modifier, enabled, colors ?: RadioButtonDefaults.colors(), interactionSource)
}

/**
 * Material's FilterChip; under Dot a capsule with a 1 dp `outline` border (an interactive outline, DESIGN-DOT risk 5),
 * selected inverted, and no leading icon while selected (inversion shows the state; the check would repeat it).
 */
@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = FilterChipDefaults.shape,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
    border: BorderStroke? = FilterChipDefaults.filterChipBorder(enabled, selected),
    interactionSource: MutableInteractionSource? = null,
) {
    val dot = LocalUiStyle.current.isDot
    M3FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = if (dot && selected) null else leadingIcon,
        trailingIcon = trailingIcon,
        shape = if (dot) CircleShape else shape,
        colors = colors,
        border = if (dot) FilterChipDefaults.filterChipBorder(enabled, selected, borderColor = MaterialTheme.colorScheme.outline) else border,
        interactionSource = interactionSource,
    )
}

/** Material's AssistChip; under Dot a capsule with a 1 dp `outline` border. */
@Composable
fun AssistChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = AssistChipDefaults.shape,
    colors: ChipColors = AssistChipDefaults.assistChipColors(),
    border: BorderStroke? = AssistChipDefaults.assistChipBorder(enabled),
    interactionSource: MutableInteractionSource? = null,
) {
    val dot = LocalUiStyle.current.isDot
    M3AssistChip(
        onClick = onClick,
        label = label,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        shape = if (dot) CircleShape else shape,
        colors = colors,
        border = if (dot) AssistChipDefaults.assistChipBorder(enabled, borderColor = MaterialTheme.colorScheme.outline) else border,
        interactionSource = interactionSource,
    )
}

/** Material's InputChip; under Dot a capsule with a 1 dp `outline` border. */
@Composable
fun InputChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    avatar: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = InputChipDefaults.shape,
    colors: SelectableChipColors = InputChipDefaults.inputChipColors(),
    border: BorderStroke? = InputChipDefaults.inputChipBorder(enabled, selected),
    interactionSource: MutableInteractionSource? = null,
) {
    val dot = LocalUiStyle.current.isDot
    M3InputChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        avatar = avatar,
        trailingIcon = trailingIcon,
        shape = if (dot) CircleShape else shape,
        colors = colors,
        border = if (dot) InputChipDefaults.inputChipBorder(enabled, selected, borderColor = MaterialTheme.colorScheme.outline) else border,
        interactionSource = interactionSource,
    )
}

/**
 * Material's FilledTonalButton. Under Dot the tonal role is white, which would make it look like the primary button,
 * so it is drawn outlined (DESIGN-DOT 5, "tonal becomes outlined"); a caller's colours are Standard choices.
 */
@Composable
fun FilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.filledTonalShape,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    if (LocalUiStyle.current.isDot) {
        OutlinedButton(onClick, modifier, enabled, contentPadding = contentPadding, interactionSource = interactionSource, content = content)
    } else {
        M3FilledTonalButton(onClick, modifier, enabled, shape, colors, contentPadding = contentPadding, interactionSource = interactionSource, content = content)
    }
}

/** Material's FilledTonalIconButton; under Dot an outlined icon button, for the same reason as [FilledTonalButton]. */
@Composable
fun FilledTonalIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    if (LocalUiStyle.current.isDot) {
        M3OutlinedIconButton(onClick, modifier, enabled, interactionSource = interactionSource, content = content)
    } else {
        M3FilledTonalIconButton(onClick, modifier, enabled, colors = colors, interactionSource = interactionSource, content = content)
    }
}

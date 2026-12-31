package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.Availability
import com.markfoundry.gallery.settings.ChoiceSetting
import com.markfoundry.gallery.settings.IntSetting
import com.markfoundry.gallery.settings.Setting
import com.markfoundry.gallery.settings.SettingsIndex
import com.markfoundry.gallery.settings.ToggleSetting
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.PRESS_SCALE_KEY
import com.markfoundry.gallery.ui.components.WellTone
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.FilledTonalIconButton
import com.markfoundry.gallery.ui.components.dot.Slider
import com.markfoundry.gallery.ui.components.dot.Switch
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.tabular
import kotlin.math.roundToInt

/**
 * The few one-off sizes of the settings screens (everything else is `Spacing`, `Corners`, `WellSize` or a Look token).
 * Kept here so DpLiteralLintTest counts them in one place.
 */
internal object SettingsDimens {
    /** The live preview card on App look (design 5.39). */
    val previewHeight = 220.dp

    /** Each Look preview on the home card (design 5.38). */
    val lookPreviewHeight = 74.dp

    /** The ring around the selected accent swatch and the selected Look preview (design 5.38, 5.40). */
    val ring = 3.dp

    /** The sliding thumb of a segmented control, inside its 48 dp track. */
    val segmentThumb = Spacing.touchTarget - Spacing.s
}

/** Material's disabled content alpha (design 2.1). */
internal const val DISABLED = 0.38f

/**
 * A row's container: a segment of a group (`surfaceContainer`, [shape] from `segmentShape`) that can be tapped and
 * long-pressed, and that flashes `secondaryContainer` once when [highlight] is set (a search result landing on it).
 */
@Composable
fun RowSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    highlight: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    role: Role? = null,
    onClickLabel: String? = null,
    semantics: (SemanticsPropertyReceiver.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val flash = remember { Animatable(0f) }
    LaunchedEffect(highlight) {
        if (highlight) {
            flash.animateTo(1f, motion.tweenOrFade(FLASH_IN_MS))
            flash.animateTo(0f, motion.tweenOrFade(FLASH_OUT_MS))
        }
    }
    val longClick by rememberUpdatedState(onLongClick)
    val interaction = remember { MutableInteractionSource() }
    val clickable = when {
        onClick != null -> Modifier.combinedClickable(
            interactionSource = interaction,
            indication = ripple(),
            enabled = enabled,
            role = role,
            onClickLabel = onClickLabel,
            onLongClickLabel = if (onLongClick != null) "Reset to default" else null,
            onLongClick = onLongClick,
            onClick = onClick,
        )
        // Rows whose controls take the taps (sliders, steppers, segments): long press only, and no ripple on a tap.
        onLongClick != null -> Modifier
            .pointerInput(Unit) { detectTapGestures(onLongPress = { longClick?.invoke() }) }
            .semantics {
                onLongClick("Reset to default") {
                    longClick?.invoke()
                    true
                }
            }
        else -> Modifier
    }.then(if (semantics != null) Modifier.semantics(mergeDescendants = true, properties = semantics) else Modifier)
    // Press feedback (design 7.8): tappable rows scale like cards. Dot: an outlined group with no fill, which a
    // scaling row would break apart, so only the ripple shows a press and the flash fills from nothing.
    val dot = LocalUiStyle.current.isDot
    val press = if (onClick != null && !dot) Modifier.pressScale(interaction) else Modifier
    val fill = if (dot) lerp(Color.Transparent, c.surfaceContainerHighest, flash.value) else lerp(c.surfaceContainer, c.secondaryContainer, flash.value)
    val outline = if (dot) Modifier.dotSegmentOutline(shape) else Modifier
    Surface(shape = if (dot) shape.forDot() else shape, color = fill, modifier = modifier.fillMaxWidth().then(press).then(outline)) {
        Column(clickable.heightIn(min = LocalLookTokens.current.listItemMinHeight), content = content)
    }
}

/**
 * The inside of a standard row: optional icon well, title, supporting text, a trailing part. [alignTop] puts the icon and
 * the trailing part level with the title instead of the middle of the row, for a row whose text runs long. [below] sits
 * under the supporting text, in the text column (a "Details" link). [destructive]: the row deletes something, so its title
 * and icon take the error colour, as `SegmentedListItem(destructive = true)` does: one look for every such row.
 */
@Composable
fun RowContent(
    title: String,
    supporting: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    alignTop: Boolean = false,
    below: (@Composable ColumnScope.() -> Unit)? = null,
    destructive: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val motion = LocalMotion.current
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LocalLookTokens.current.listItemMinHeight)
            .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)
            .alpha(enabledAlpha(enabled)),
        verticalAlignment = if (alignTop) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (icon != null) IconWell(icon, tone = if (destructive) WellTone.ERROR else WellTone.SECONDARY)
        // A helper line that appears or changes (a setting becomes disabled) grows the row instead of jumping.
        Column(Modifier.weight(1f).animateContentSize(motion.spatial())) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified)
            if (!supporting.isNullOrEmpty()) {
                Text(supporting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            below?.invoke(this)
        }
        trailing?.invoke()
    }
}

/** The search-result flash: in quickly, out slowly (design 5.38). */
private const val FLASH_IN_MS = 150
private const val FLASH_OUT_MS = 450

/** Content that changes size inside an [AnimatedContent] resizes with the spatial token (a snap when reduced). */
internal fun sizeTransform(motion: MotionTokens) = SizeTransform(clip = false) { _, _ -> motion.spatial(IntSize.VisibilityThreshold) }

/** Enabled and disabled content fade into each other (design 2.1 disabled alpha). */
@Composable
fun enabledAlpha(enabled: Boolean): Float =
    animateFloatAsState(if (enabled) 1f else DISABLED, LocalMotion.current.effects(), label = "enabled").value

/** Which way a changed number rolls: 1 up (bigger), -1 down, 0 for text that is not a number or did not change. */
internal fun rollDirection(from: String, to: String): Int {
    fun number(s: String) = Regex("""-?\d+""").find(s)?.value?.toIntOrNull()
    val a = number(from)
    val b = number(to)
    return when {
        a == null || b == null || a == b -> 0
        b > a -> 1
        else -> -1
    }
}

/**
 * Text that changes in place (values, counts, the look's name): numbers roll half a line up or down with a fade,
 * words cross-fade (design 7.8). Reduced motion keeps only the fade.
 */
@Composable
fun RollingText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, maxLines: Int = 1) {
    val motion = LocalMotion.current
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            val dir = rollDirection(initialState, targetState)
            if (motion.reduced || dir == 0) {
                fadeIn(motion.effects()) togetherWith fadeOut(motion.effects())
            } else {
                (slideInVertically(motion.spatialFast(IntOffset.VisibilityThreshold)) { it * dir / 2 } + fadeIn(motion.effects())) togetherWith
                    (slideOutVertically(motion.spatialFast(IntOffset.VisibilityThreshold)) { -it * dir / 2 } + fadeOut(motion.effects()))
            }.using(sizeTransform(motion))
        },
        modifier = modifier,
        label = "rolling",
    ) { Text(it, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis) }
}

/** The small heading above a group ("Video", "Sharing"). It starts where the text of a row without an icon starts. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .padding(start = Spacing.listItemHorizontal, top = Spacing.sm, bottom = Spacing.xs)
            .semantics { heading() },
    )
}

/** The chevron at the end of a row that opens a page. */
@Composable
fun Chevron() {
    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A row that opens something: page links on home, Open Trash, a system page. "Grid. 4 columns, by day. Button". */
@Composable
fun NavRow(
    title: String,
    summary: String?,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingText: String? = null,
    highlight: Boolean = false,
    enabled: Boolean = true,
) {
    RowSurface(shape, modifier, highlight = highlight, enabled = enabled, onClick = onClick, role = Role.Button) {
        RowContent(title, summary, enabled = enabled, icon = icon) {
            if (trailingText != null) {
                RollingText(trailingText, MaterialTheme.typography.labelLarge, MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Chevron()
        }
    }
}

/** Everything a setting row needs from the screen. */
class RowEnv(
    val availability: Availability,
    val onChange: ((com.markfoundry.gallery.settings.AppSettings) -> com.markfoundry.gallery.settings.AppSettings) -> Unit,
    val onReset: (Setting<*>) -> Unit,
    val highlight: Boolean,
) {
    val enabled: Boolean get() = availability !is Availability.Disabled

    /** The helper line: why it is disabled, else the setting's own summary. */
    fun supporting(default: String?): String? = (availability as? Availability.Disabled)?.reason ?: default
}

/** Long press on any setting row: "Reset to default" (design 5.38). */
@Composable
internal fun ResetMenu(expanded: Boolean, changed: Boolean, onDismiss: () -> Unit, onReset: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        DropdownMenuItem(
            text = { Text(if (changed) "Reset to default" else "Already the default") },
            leadingIcon = { Icon(Icons.Outlined.RestartAlt, contentDescription = null) },
            enabled = changed,
            onClick = {
                onDismiss()
                onReset()
            },
        )
    }
}

/** A switch row. [title] overrides the setting's title (the sort order switch names what it does). */
@Composable
fun ToggleRow(
    setting: ToggleSetting,
    s: com.markfoundry.gallery.settings.AppSettings,
    env: RowEnv,
    shape: Shape,
    title: String = setting.title,
    supporting: String? = setting.summary,
) {
    val checked = setting.get(s)
    val haptics = LocalHaptics.current
    var menu by remember { mutableStateOf(false) }
    fun toggle() {
        haptics.perform(if (checked) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
        env.onChange(SettingsIndex.change(setting, !checked))
    }
    Box {
        RowSurface(
            shape,
            highlight = env.highlight,
            enabled = env.enabled,
            onClick = ::toggle,
            onLongClick = { menu = true },
            role = Role.Switch,
            semantics = { toggleableState = ToggleableState(checked) },
        ) {
            RowContent(title, env.supporting(supporting), enabled = env.enabled) { SettingSwitch(checked, env.enabled, onChange = null) }
        }
        ResetMenu(menu, setting.isChanged(s), { menu = false }) { env.onReset(setting) }
    }
}

/** Material's switch with the check on its thumb when on. [onChange] null: the row handles the tap. */
@Composable
fun SettingSwitch(checked: Boolean, enabled: Boolean, onChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        modifier = modifier,
        enabled = enabled,
        // Dot: the thumb is a plain dot (DESIGN-DOT 5, "Switch").
        thumbContent = if (checked && !LocalUiStyle.current.isDot) {
            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.width(SwitchDefaults.IconSize)) }
        } else {
            null
        },
    )
}

/**
 * A choice: a segmented control under the title, or (for long lists) the current value with a dropdown menu.
 */
@Composable
fun ChoiceRow(
    setting: ChoiceSetting<*>,
    s: com.markfoundry.gallery.settings.AppSettings,
    env: RowEnv,
    shape: Shape,
) {
    val selected = setting.selectedIndex(s)
    var menu by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    val haptics = LocalHaptics.current
    fun pick(i: Int) {
        if (i == selected) return
        // The Style segment is confirmed by touch (DESIGN-DOT 6).
        if (setting === SettingsRegistry.uiStyle) haptics.perform(HapticFeedbackType.Confirm)
        env.onChange(SettingsIndex.change(anyOf(setting), setting.options[i].value))
    }
    Box {
        if (setting.menu) {
            RowSurface(shape, highlight = env.highlight, enabled = env.enabled, onClick = { picker = true }, onLongClick = { menu = true }, role = Role.DropdownList) {
                RowContent(setting.title, env.supporting(setting.summary), enabled = env.enabled) {
                    RollingText(setting.label(s), MaterialTheme.typography.labelLarge, MaterialTheme.colorScheme.primary)
                    Icon(Icons.Outlined.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // The menu hangs from the value that was tapped (the row's trailing end), not from the row's left edge.
            Box(Modifier.align(Alignment.BottomEnd).padding(end = Spacing.listItemHorizontal)) {
                DropdownMenu(expanded = picker, onDismissRequest = { picker = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    setting.options.forEachIndexed { i, o ->
                        DropdownMenuItem(
                            text = { Text(o.label) },
                            trailingIcon = if (i == selected) ({ Icon(if (LocalUiStyle.current.isDot) Icons.Outlined.Check else Icons.Filled.Check, contentDescription = "Selected") }) else null,
                            onClick = {
                                picker = false
                                pick(i)
                            },
                        )
                    }
                }
            }
        } else {
            RowSurface(shape, highlight = env.highlight, enabled = env.enabled, onLongClick = { menu = true }) {
                Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)) {
                    Column(Modifier.alpha(enabledAlpha(env.enabled)).animateContentSize(LocalMotion.current.spatial())) {
                        Text(setting.title, style = MaterialTheme.typography.bodyLarge)
                        env.supporting(setting.summary)?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    SegmentedChoice(
                        labels = setting.options.map { it.label },
                        selected = selected,
                        onSelect = ::pick,
                        enabled = env.enabled,
                        description = setting.title,
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
        }
        ResetMenu(menu, setting.isChanged(s), { menu = false }) { env.onReset(setting) }
    }
}

@Suppress("UNCHECKED_CAST")
private fun anyOf(setting: ChoiceSetting<*>): Setting<Any?> = setting as Setting<Any?>

/** A slider with its value at the end of the title line; the value and unit are read out ("Tile corners, 12 dp"). */
@Composable
fun SliderRow(
    setting: IntSetting,
    s: com.markfoundry.gallery.settings.AppSettings,
    env: RowEnv,
    shape: Shape,
    below: (@Composable (draft: Int) -> Unit)? = null,
) {
    val value = setting.get(s)
    val haptics = LocalHaptics.current
    var draft by remember(setting) { mutableFloatStateOf(value.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    // Follow changes made elsewhere (reset, undo, restore, a look), but never fight the finger.
    LaunchedEffect(value) { if (!dragging) draft = value.toFloat() }
    val shown = setting.snap(draft)
    var menu by remember { mutableStateOf(false) }
    Box {
        RowSurface(shape, highlight = env.highlight, enabled = env.enabled, onLongClick = { menu = true }) {
            Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical).alpha(enabledAlpha(env.enabled))) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(setting.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    RollingText(setting.format(shown), MaterialTheme.typography.labelLarge.tabular, MaterialTheme.colorScheme.primary)
                }
                env.supporting(setting.summary)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(
                    value = draft,
                    onValueChange = { f ->
                        dragging = true
                        val before = setting.snap(draft)
                        draft = f
                        val now = setting.snap(f)
                        if (now != before) {
                            haptics.perform(HapticFeedbackType.SegmentFrequentTick)
                            if (setting.live) env.onChange(SettingsIndex.change(setting, now))
                        }
                    },
                    onValueChangeFinished = {
                        dragging = false
                        val now = setting.snap(draft)
                        draft = now.toFloat()
                        if (now != value) env.onChange(SettingsIndex.change(setting, now))
                    },
                    valueRange = setting.min.toFloat()..setting.max.toFloat(),
                    steps = if (setting.steps <= 16) setting.steps else 0,
                    enabled = env.enabled,
                    modifier = Modifier.semantics {
                        contentDescription = setting.title
                        stateDescription = spoken(setting, shown)
                    },
                )
                below?.invoke(shown)
            }
        }
        ResetMenu(menu, setting.isChanged(s), { menu = false }) { env.onReset(setting) }
    }
}

/** "12 dp", "4 columns", "120 percent": what TalkBack says for a value. */
internal fun spoken(setting: IntSetting, v: Int): String = when (setting.unit) {
    "" -> setting.format(v)
    else -> "$v ${setting.unit}"
}

/** Minus, the value, plus. One adjustable node for TalkBack (swipe up or down to change it). */
@Composable
fun StepperRow(setting: IntSetting, s: com.markfoundry.gallery.settings.AppSettings, env: RowEnv, shape: Shape) {
    val value = setting.get(s)
    var menu by remember { mutableStateOf(false) }
    fun set(v: Int) {
        val next = v.coerceIn(setting.min, setting.max)
        if (next != value) env.onChange(SettingsIndex.change(setting, next))
    }
    Box {
        RowSurface(
            shape,
            highlight = env.highlight,
            enabled = env.enabled,
            onLongClick = { menu = true },
            semantics = {
                stateDescription = spoken(setting, value)
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), setting.min.toFloat()..setting.max.toFloat(), setting.steps)
                setProgress { target ->
                    set(target.roundToInt())
                    true
                }
            },
        ) {
            RowContent(setting.title, env.supporting(setting.summary), enabled = env.enabled) {
                StepButton(Icons.Outlined.Remove, "Fewer", env.enabled && value > setting.min) { set(value - setting.step) }
                RollingText(
                    "$value",
                    MaterialTheme.typography.titleMedium.tabular.monoIfDot(),
                    MaterialTheme.colorScheme.onSurface,
                    Modifier.widthIn(min = Spacing.l),
                )
                StepButton(Icons.Outlined.Add, "More", env.enabled && value < setting.max) { set(value + setting.step) }
            }
        }
        ResetMenu(menu, setting.isChanged(s), { menu = false }) { env.onReset(setting) }
    }
}

/** A stepper's minus or plus: a tonal icon button that presses in like a key (design 7.8). */
@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    FilledTonalIconButton(onClick = onClick, enabled = enabled, interactionSource = interaction, modifier = Modifier.pressScale(interaction, PRESS_SCALE_KEY)) {
        Icon(icon, contentDescription = description)
    }
}

/**
 * The segmented control of design 6.4: a `surfaceContainerHigh` track, the selected segment a `surface` thumb with a
 * 1 dp shadow that slides with the fast spatial spring. Segments share the width equally; when one label is too long for
 * its equal share but all of them fit side by side, the spare width is shared out instead (a long label next to two short
 * ones is not cut, and nothing scrolls); when they do not fit side by side (large text) up to four options are laid out in
 * a grid of equal cells, down to one column, with the label of a one-column cell allowed to wrap, so every label is read
 * whole; only a control with more options than that scrolls instead of clipping ([SegmentWidths.plan]). Each segment is a
 * 48 dp tall radio button.
 * Dot (DESIGN-DOT 5, 7.D9): an outlined capsule, the selected segment inverted with no shadow, hopping in 3 steps.
 */
@Composable
fun SegmentedChoice(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String? = null,
) {
    val c = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val dot = LocalUiStyle.current.isDot
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val bounds = remember(labels.size) { mutableStateListOf<SegmentBounds>().apply { repeat(labels.size) { add(SegmentBounds.NONE) } } }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // What each label needs on one line, in whole pixels, with the padding as the box rounds it (each side on its own).
        val shown = labels.map { dotCase(it) }
        val padPx = SegmentWidths.paddingPx(Spacing.sm.value, density.density)
        val natural = remember(shown, labelStyle, density, measurer, padPx) {
            shown.map { measurer.measure(it, labelStyle, maxLines = 1).size.width + padPx }
        }
        // The track pads each side by Spacing.xs (each side rounded on its own), so the cells share what is left of the full width.
        val trackPx = constraints.maxWidth - SegmentWidths.paddingPx(Spacing.xs.value, density.density)
        val plan = SegmentWidths.plan(natural, trackPx)
        val grid = plan as? SegmentPlan.Grid
        val wrap = grid != null && grid.columns == 1
        val trackShape = if (grid == null) CircleShape else RoundedCornerShape(Spacing.touchTarget / 2)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(trackShape)
                .then(if (dot) Modifier.dotOutline(trackShape) else Modifier.background(c.surfaceContainerHigh))
                .alpha(if (enabled) 1f else DISABLED)
                .padding(horizontal = Spacing.xs),
        ) {
            // A control that scrolls opens with the chosen segment in view, and brings a newly chosen one into view.
            val scroll = rememberScrollState()
            val viewport = trackPx
            var placed by remember { mutableStateOf(false) }
            val chosen = bounds.getOrNull(selected)
            LaunchedEffect(selected, chosen, scroll.maxValue, viewport) {
                if (chosen == null || chosen.w <= 0 || scroll.maxValue <= 0) return@LaunchedEffect
                val goal = StripLayout.scrollTarget(scroll.value, viewport, chosen.x, chosen.w, scroll.maxValue)
                if (goal != scroll.value) {
                    if (placed) scroll.animateScrollTo(goal) else scroll.scrollTo(goal)
                }
                placed = true
            }
            Box(if (grid == null) Modifier.horizontalScroll(scroll) else Modifier, contentAlignment = Alignment.TopStart) {
                val target = bounds.getOrNull(selected)
                if (target != null && target.w > 0) {
                    val hop = if (dot) motion.ratchet<Int>(HOP_STEPS, HOP_MS) else motion.spatialFast()
                    val x by animateIntAsState(target.x, hop, label = "thumbX")
                    val y by animateIntAsState(target.y, hop, label = "thumbY")
                    val w by animateIntAsState(target.w, hop, label = "thumbW")
                    // The thumb sits in the segment with the same inset above and below as a 48 dp row gives it.
                    val inset = with(density) { (Spacing.touchTarget - SettingsDimens.segmentThumb).roundToPx() }
                    Box(
                        Modifier
                            .offset { IntOffset(x, y + inset / 2) }
                            .width(with(density) { w.coerceAtLeast(0).toDp() })
                            .height(with(density) { (target.h - inset).coerceAtLeast(0).toDp() })
                            .then(if (dot) Modifier.background(c.onSurface, CircleShape) else Modifier.shadow(1.dp, CircleShape).background(c.surface, CircleShape)),
                    )
                }
                @Composable
                fun Segment(i: Int, modifier: Modifier) {
                    val on = i == selected
                    val onColor = if (dot) c.surface else c.onSurface
                    val color by animateColorAsState(if (on) onColor else c.onSurfaceVariant, if (dot) motion.ratchet(HOP_STEPS, HOP_MS) else motion.effects(), label = "segment")
                    Box(
                        modifier
                            .heightIn(min = Spacing.touchTarget)
                            .onPlaced {
                                // From the start edge (right in RTL), which is where scrolling and the offset of the thumb count from.
                                val row = it.parentLayoutCoordinates
                                val rowWidth = row?.size?.width ?: 0
                                bounds[i] = SegmentBounds(
                                    StripLayout.fromStart(it.positionInParent().x.roundToInt(), it.size.width, rowWidth, rtl),
                                    (row?.positionInParent()?.y ?: 0f).roundToInt() + it.positionInParent().y.roundToInt(),
                                    it.size.width,
                                    it.size.height,
                                )
                            }
                            .clip(CircleShape)
                            .selectable(selected = on, enabled = enabled, role = Role.RadioButton) { onSelect(i) }
                            .padding(horizontal = Spacing.sm),
                        contentAlignment = Alignment.Center,
                    ) {
                        // A label is one line wherever it fits; a one-column cell lets a label that is wider than the track wrap as far as it needs (the cell grows with it).
                        Text(
                            shown[i],
                            style = labelStyle,
                            color = color,
                            maxLines = if (wrap) Int.MAX_VALUE else 1,
                            softWrap = wrap,
                            textAlign = TextAlign.Center,
                            overflow = TextOverflow.Visible,
                        )
                    }
                }
                val group = Modifier
                    .selectableGroup()
                    .semantics { if (description != null) contentDescription = description }
                if (grid == null) {
                    Row(group) {
                        val widths = (plan as? SegmentPlan.Shared)?.widths
                        val share = with(density) { (trackPx / labels.size.coerceAtLeast(1)).toDp() }
                        labels.indices.forEach { i ->
                            Segment(i, if (widths == null) Modifier.widthIn(min = share) else Modifier.width(with(density) { widths[i].toDp() }))
                        }
                    }
                } else {
                    Column(group.fillMaxWidth()) {
                        labels.indices.chunked(grid.columns).forEach { cells ->
                            Row(Modifier.fillMaxWidth()) { cells.forEach { i -> Segment(i, Modifier.weight(1f)) } }
                        }
                    }
                }
            }
        }
    }
}

/** Where a segment was placed, in pixels from the start edge and the top of the cells. [NONE] before the first layout. */
private data class SegmentBounds(val x: Int, val y: Int, val w: Int, val h: Int) {
    companion object {
        val NONE = SegmentBounds(0, 0, 0, 0)
    }
}

/** How a [SegmentedChoice] lays its segments out at the width it has (see [SegmentWidths.plan]). */
internal sealed interface SegmentPlan {
    /** One row of equal shares (a label that needs more grows its segment; with too many options for a grid the row scrolls). */
    data object Equal : SegmentPlan

    /** One row; each segment is its natural width plus an equal part of what is spare, so the row fills the track. */
    class Shared(val widths: List<Int>) : SegmentPlan

    /** Rows of [columns] equal cells (one column is a stacked list), for labels that do not fit side by side. */
    class Grid(val columns: Int) : SegmentPlan
}

/**
 * How the segments of a [SegmentedChoice] share its width. Units are WHOLE PIXELS, because a segment's box is laid out in pixels and a
 * label that gets one pixel too little wraps ("Match phone theme" showed as "Match phone").
 */
internal object SegmentWidths {
    /** The most options that are laid out in a grid when they do not fit in one row; more of them scroll. */
    const val MAX_GRID = 4

    /**
     * What a segment's padding takes on both sides, in pixels. A box rounds each side on its own: 12 dp is 31.5 px at density 2.625, so
     * each side takes 32 and both take 64, not the 63 that doubling the unrounded value gives.
     */
    fun paddingPx(paddingDp: Float, density: Float): Int = 2 * (paddingDp * density).roundToInt()

    /**
     * [naturalPx]: what each label needs on one line, padding included; [availablePx]: the width of the track. Null means "equal shares,
     * and a segment whose label needs more grows to fit" (labels that fit their share, or labels that do not fit at all). A list means one
     * label is too long for its equal share but all of them fit side by side: every segment gets its natural width plus an equal part of
     * what is spare (the odd pixels to the first ones), so the control fills the track to the last pixel and nothing is cut or scrolls.
     */
    fun fixed(naturalPx: List<Int>, availablePx: Int): List<Int>? {
        val n = naturalPx.size
        if (n == 0) return null
        if (naturalPx.all { it * n <= availablePx }) return null
        val spare = availablePx - naturalPx.sum()
        if (spare < 0) return null
        return naturalPx.mapIndexed { i, w -> w + spare / n + if (i < spare % n) 1 else 0 }
    }

    /**
     * The layout for these labels. Side by side when they fit ([fixed]); otherwise, for up to [MAX_GRID] options, the most columns that
     * divide the options evenly and give each cell the width of the widest label (two options stack, four make two by two), and one
     * column when not even that fits (the label then wraps); more options than that stay in one row that scrolls.
     */
    fun plan(naturalPx: List<Int>, availablePx: Int): SegmentPlan {
        val n = naturalPx.size
        val shared = fixed(naturalPx, availablePx)
        if (n == 0 || (shared == null && naturalPx.all { it * n <= availablePx })) return SegmentPlan.Equal
        if (shared != null) return SegmentPlan.Shared(shared)
        if (n > MAX_GRID) return SegmentPlan.Equal
        val widest = naturalPx.max()
        val columns = (n downTo 1).first { n % it == 0 && (it == 1 || it * widest <= availablePx) }
        return SegmentPlan.Grid(columns)
    }
}

/** The Dot hop of a segmented thumb (DESIGN-DOT 7.D9). */
private const val HOP_STEPS = 3
private const val HOP_MS = 60

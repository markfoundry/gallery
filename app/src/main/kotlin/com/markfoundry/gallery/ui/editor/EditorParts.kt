package com.markfoundry.gallery.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.dot.DotCounter
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.Slider
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/**
 * A chip for the editor's rows (6.4): 32 dp high (28 compact) with 16 dp corners, 48 dp to touch. Selected is
 * `secondaryContainer`; [dot] adds the 6 dp `primary` mark of a changed control (5.13); [onLongClick] resets it.
 * Dot (DESIGN-DOT 5, editor): a capsule with a 1 dp `outline` border, selected inverted, the changed mark signal red.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EditorChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    dot: Boolean = false,
    role: Role = Role.RadioButton,
    onLongClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val dotStyle = LocalUiStyle.current.isDot
    val chipShape = if (dotStyle) CircleShape else GalleryShape.m
    val container by animateColorAsState(if (selected) scheme.secondaryContainer else Color.Transparent, motion.effects(), label = "chipBg")
    val content by animateColorAsState(if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant, motion.effects(), label = "chipFg")
    val border by animateColorAsState(if (selected) Color.Transparent else if (dotStyle) scheme.outline else scheme.outlineVariant, motion.effects(), label = "chipLine")
    val interaction = remember { MutableInteractionSource() }
    val on = selected
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .alpha(if (enabled) 1f else DISABLED),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .height(LocalLookTokens.current.chipHeight)
                .clip(chipShape)
                .background(container)
                .border(EditorMetrics.colourRing / 2, border, chipShape)
                .combinedClickable(
                    interactionSource = interaction,
                    enabled = enabled,
                    role = role,
                    onClick = onClick,
                    onLongClick = onLongClick,
                )
                // On the clickable node, so TalkBack says which chip is chosen (or whether Auto is on).
                .semantics { if (role == Role.Switch) toggleableState = ToggleableState(on) else this.selected = on }
                .padding(horizontal = Spacing.listItemHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            if (leadingIcon != null) Icon(leadingIcon, contentDescription = null, tint = content, modifier = Modifier.size(Spacing.m + Spacing.xs / 2))
            Text(dotCase(label), style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
            AnimatedVisibility(dot, enter = scaleIn(motion.spatialFast()) + fadeIn(motion.effects()), exit = scaleOut(motion.spatialFast()) + fadeOut(motion.effects())) {
                Box(Modifier.size(EditorMetrics.changedDot).background(if (dotStyle) scheme.error else scheme.primary, CircleShape))
            }
        }
    }
}

private val toolIcons = mapOf(
    EditorTool.CROP to (Icons.Outlined.Crop to Icons.Filled.Crop),
    EditorTool.ADJUST to (Icons.Outlined.Tune to Icons.Filled.Tune),
    EditorTool.FILTERS to (Icons.Outlined.AutoFixHigh to Icons.Filled.AutoFixHigh),
    EditorTool.MARKUP to (Icons.Outlined.Draw to Icons.Filled.Draw),
)

/**
 * The four tool tabs (5.11): an icon in a 64 x 36 pill (selected `secondaryContainer`, filled icon) over a labelMedium
 * label. A tab row for TalkBack ("Adjust, tab, 2 of 4, selected"). [vertical] stacks them for the side layout (4.5).
 * Dot (DESIGN-DOT 5): an outlined circle around the icon, the inverted capsule when chosen, Outlined icons only.
 */
@Composable
internal fun ToolTabs(selected: EditorTool, onSelect: (EditorTool) -> Unit, enabled: Boolean, vertical: Boolean, modifier: Modifier = Modifier) {
    val tools = EditorTool.entries
    val group = Modifier
        .selectableGroup()
        .semantics {
            contentDescription = EditorCopy.TOOLS
            collectionInfo = if (vertical) CollectionInfo(tools.size, 1) else CollectionInfo(1, tools.size)
        }
    val tab: @Composable (EditorTool, Modifier) -> Unit = { tool, m -> ToolTab(tool, tool == selected, enabled, vertical, onSelect, m) }
    if (vertical) {
        Column(modifier.then(group), verticalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
            tools.forEach { tab(it, Modifier) }
        }
    } else {
        Row(modifier.then(group).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            tools.forEach { tab(it, Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun ToolTab(tool: EditorTool, selected: Boolean, enabled: Boolean, vertical: Boolean, onSelect: (EditorTool) -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val pill by animateColorAsState(if (selected) scheme.secondaryContainer else Color.Transparent, motion.effects(), label = "tabPill")
    // The icon sits on the pill; the label sits on the editor background, so it takes onSurface (M3 navigation).
    val ink by animateColorAsState(if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant, motion.effects(), label = "tabInk")
    val labelInk by animateColorAsState(if (selected) scheme.onSurface else scheme.onSurfaceVariant, motion.effects(), label = "tabLabel")
    // The pill grows out from the icon when its tab is chosen.
    val width by animateDpAsState(if (selected) EditorMetrics.toolPillWidth else EditorMetrics.toolPillHeight, motion.spatialFast(), label = "tabWidth")
    val dot = LocalUiStyle.current.isDot
    val (outlined, filledIcon) = toolIcons.getValue(tool)
    val filled = if (dot) outlined else filledIcon
    val ring by animateColorAsState(if (dot && !selected) scheme.outline else Color.Transparent, motion.effects(), label = "tabRing")
    Column(
        modifier
            .alpha(if (enabled) 1f else DISABLED)
            .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = { onSelect(tool) })
            .semantics {
                collectionItemInfo = if (vertical) CollectionItemInfo(tool.ordinal, 1, 0, 1) else CollectionItemInfo(0, 1, tool.ordinal, 1)
            }
            .padding(vertical = Spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(EditorMetrics.toolPillWidth, EditorMetrics.toolPillHeight),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(width, EditorMetrics.toolPillHeight).background(pill, CircleShape).border(DotSizes.outline, ring, CircleShape))
            Crossfade(selected, animationSpec = motion.effectsFast(), label = "tabIcon") { on ->
                Icon(if (on) filled else outlined, contentDescription = null, tint = ink)
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(dotCase(tool.label), style = MaterialTheme.typography.labelMedium, color = labelInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * "Brightness +24": the name, then the value in `primary` (onSurfaceVariant at 0), tabular figures (2.4). Dot
 * (DESIGN-DOT 5, D11): the name in mono capitals and the value in dot type at dot.header, changing through D2.
 */
@Composable
internal fun ValueLabel(name: String?, value: String, active: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    if (LocalUiStyle.current.isDot) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            if (name != null) Text(name.uppercase(), style = MaterialTheme.typography.labelLarge, color = scheme.onSurface, maxLines = 1)
            DotCounter(
                value,
                DotType.header,
                color = if (active) scheme.onSurface else scheme.onSurfaceVariant,
                spoken = listOfNotNull(name, value).joinToString(" "),
                fallback = MaterialTheme.typography.labelLarge,
            )
        }
        return
    }
    val number by animateColorAsState(if (active) scheme.primary else scheme.onSurfaceVariant, motion.effects(), label = "valueInk")
    Text(
        buildAnnotatedString {
            if (name != null) withStyle(SpanStyle(color = scheme.onSurface)) { append(name); append(" ") }
            withStyle(SpanStyle(color = number)) { append(value) }
        },
        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = modifier.fillMaxWidth(),
    )
}

/** A once-per-session fact about the copy (5.11): "The copy is saved as JPEG.", the HDR and Motion notes. */
@Composable
internal fun NoteLine(text: String?, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    // Keep the last text while the line folds away.
    var last by remember { mutableStateOf(text) }
    if (text != null) last = text
    AnimatedVisibility(
        visible = text != null,
        enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
        exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
        modifier = modifier,
    ) {
        Banner(
            last.orEmpty(),
            icon = Icons.Outlined.Info,
            tone = BannerTone.NEUTRAL,
            modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.xs),
        )
    }
}

/**
 * A Material slider that shows its op as pending while dragging and records it once on release, so undo steps through
 * gestures, not frames. [key] resets it when it starts controlling something else.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    label: String,
    valueText: String,
    toOp: (Float) -> EditOp,
    onPending: (EditOp) -> Unit,
    onPush: (EditOp) -> Unit,
    modifier: Modifier = Modifier,
    key: Any = label,
    enabled: Boolean = true,
) {
    val state = remember(key, range) { SliderState(value, 0, range) }
    var last by remember(key) { mutableStateOf<EditOp?>(null) }
    // Follow undo, redo and resets, but never fight the finger.
    LaunchedEffect(value) { if (!state.isDragging && state.value != value) state.value = value }
    Slider(
        state = state,
        enabled = enabled,
        onValueChange = { v ->
            state.value = v
            toOp(v).also { last = it; onPending(it) }
        },
        onValueChangeFinished = {
            last?.let(onPush)
            last = null
        },
        modifier = modifier.semantics { contentDescription = label; stateDescription = valueText },
    )
}

/** An eraser, drawn here because the frozen Material icon set has none (design 10.4, risk 5). Outlined style. */
internal val EraserIcon: ImageVector by lazy {
    ImageVector.Builder("Eraser", Spacing.l, Spacing.l, ICON_GRID, ICON_GRID).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // A block tipped on its corner, its rubber end marked off, resting on a line.
            moveTo(14.5f, 4f)
            lineTo(20f, 9.5f)
            lineTo(11.5f, 18f)
            lineTo(6f, 12.5f)
            close()
            moveTo(10.25f, 8.25f)
            lineTo(15.75f, 13.75f)
            moveTo(4f, 20f)
            lineTo(20f, 20f)
        }
    }.build()
}

/** Width cap for one control row in the side layout and on tablets. */
internal val ControlsMaxWidth = Spacing.xxl * 12

/** Keeps a row of controls from stretching across a tablet. */
internal fun Modifier.controlsWidth(): Modifier = this.widthIn(max = ControlsMaxWidth).fillMaxWidth()

private const val ICON_GRID = 24f
private const val DISABLED = 0.38f

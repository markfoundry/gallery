package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Availability
import com.markfoundry.gallery.settings.ChoiceSetting
import com.markfoundry.gallery.settings.IntSetting
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.ToggleSetting
import com.markfoundry.gallery.ui.theme.AccentSeeds
import com.markfoundry.gallery.ui.theme.dynamicColorAvailable
import com.markfoundry.gallery.ui.theme.isAppDark
import com.markfoundry.gallery.ui.theme.schemeFromAccent
import kotlin.math.roundToInt

/** Where a row sits in its group: outer corners are large, inner ones small, like Android's own settings. */
enum class Position { ONLY, FIRST, MIDDLE, LAST }

private val Outer = 20.dp
private val Inner = 4.dp

@Composable
fun Segment(position: Position, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val top = if (position == Position.ONLY || position == Position.FIRST) Outer else Inner
    val bottom = if (position == Position.ONLY || position == Position.LAST) Outer else Inner
    Surface(
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
        content = content,
    )
}

/** Title with the "changed from default" dot and, in search results, an "Advanced" tag. */
@Composable
fun TitleLine(title: String, changed: Boolean, advancedTag: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
        AnimatedVisibility(changed, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
            Box(
                Modifier
                    .padding(start = 8.dp)
                    .size(8.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                    .semantics { contentDescription = "Changed from default" },
            )
        }
        if (advancedTag) {
            Text(
                "Advanced",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
fun Supporting(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 2.dp),
    )
}

/** Appears only when the setting differs from its default. */
@Composable
fun ResetButton(visible: Boolean, title: String, onReset: () -> Unit) {
    AnimatedVisibility(visible, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
        IconButton(onClick = onReset) {
            Icon(Icons.Outlined.RestartAlt, contentDescription = "Reset $title to default", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Shared by every row: what to show and how to change it. */
class RowEnv(
    val settings: AppSettings,
    val availability: Availability,
    val advancedTag: Boolean,
    val onSettings: ((AppSettings) -> AppSettings) -> Unit,
    val onReset: () -> Unit,
    val haptic: (HapticFeedbackType) -> Unit,
) {
    val enabled get() = availability !is Availability.Disabled
    fun summary(default: String) = (availability as? Availability.Disabled)?.reason ?: default
}

@Composable
fun ToggleRow(setting: ToggleSetting, env: RowEnv) {
    val checked = setting.get(env.settings)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = env.enabled, role = Role.Switch) { on ->
                env.haptic(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                env.onSettings { setting.set(it, on) }
            }
            .heightIn(min = 72.dp)
            .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
            .alpha(if (env.enabled) 1f else 0.5f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            TitleLine(setting.title, setting.isChanged(env.settings), env.advancedTag)
            Supporting(env.summary(setting.summary))
        }
        ResetButton(setting.isChanged(env.settings), setting.title, env.onReset)
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = env.enabled,
            thumbContent = if (checked) {
                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }
            } else {
                null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceRow(setting: ChoiceSetting<*>, env: RowEnv) {
    val selected = setting.selectedIndex(env.settings)
    val segmented = setting.options.size <= 3 && setting.options.all { it.label.length <= 10 }
    fun pick(i: Int) {
        if (i == selected) return
        env.haptic(HapticFeedbackType.SegmentTick)
        env.onSettings { setting.select(it, i) }
    }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                TitleLine(setting.title, setting.isChanged(env.settings), env.advancedTag)
                Supporting(env.summary(setting.summary))
            }
            ResetButton(setting.isChanged(env.settings), setting.title, env.onReset)
        }
        Spacer(Modifier.size(12.dp))
        if (segmented) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(end = 12.dp)) {
                setting.options.forEachIndexed { i, option ->
                    SegmentedButton(
                        selected = i == selected,
                        onClick = { pick(i) },
                        enabled = env.enabled,
                        shape = SegmentedButtonDefaults.itemShape(i, setting.options.size),
                        label = { Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                setting.options.forEachIndexed { i, option ->
                    FilterChip(
                        selected = i == selected,
                        onClick = { pick(i) },
                        enabled = env.enabled,
                        label = { Text(option.label) },
                        shape = CircleShape,
                        leadingIcon = if (i == selected) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SliderRow(setting: IntSetting, env: RowEnv) {
    val value = setting.get(env.settings)
    fun snap(f: Float) = (setting.min + ((f - setting.min) / setting.step).roundToInt() * setting.step).coerceIn(setting.min, setting.max)
    // Long ranges (days) would draw a tick for every value: slide smoothly and snap instead.
    val steps = if (setting.steps <= 12) setting.steps else 0
    val state = remember(setting) { SliderState(value.toFloat(), steps, setting.min.toFloat()..setting.max.toFloat()) }
    // Follow changes made elsewhere (reset, undo, import, a look), but never fight the finger.
    LaunchedEffect(value) { if (!state.isDragging && snap(state.value) != value) state.value = value.toFloat() }
    val draft = snap(state.value)
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)) {
        // Value on the title line, summary below at full width: stays readable at large text sizes.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(end = 8.dp)) {
                TitleLine(setting.title, setting.isChanged(env.settings), env.advancedTag)
            }
            Text(
                setting.format(draft),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
            ResetButton(setting.isChanged(env.settings), setting.title, env.onReset)
        }
        Supporting(env.summary(setting.summary), Modifier.padding(end = 12.dp))
        Slider(
            state = state,
            onValueChange = { f ->
                val v = snap(f)
                val was = snap(state.value)
                state.value = f
                if (v != was) {
                    env.haptic(HapticFeedbackType.SegmentFrequentTick)
                    if (setting.live) env.onSettings { setting.set(it, v) }
                }
            },
            onValueChangeFinished = {
                val v = snap(state.value)
                state.value = v.toFloat()
                if (v != setting.get(env.settings)) env.onSettings { setting.set(it, v) }
            },
            enabled = env.enabled,
            modifier = Modifier
                .padding(end = 12.dp)
                .semantics { stateDescription = setting.format(draft) },
        )
        if (setting === SettingsRegistry.textScale && draft != value) {
            // The app re-lays out when the size is let go; until then this line shows what it will be.
            val base = MaterialTheme.typography.bodyLarge
            Text(
                "Text will look like this.",
                style = base.copy(fontSize = base.fontSize * (draft.toFloat() / value)),
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }
}

/**
 * Accent picker: each swatch shows the colours the theme would get (primary, secondary and tertiary), like the
 * phone's own wallpaper and style page. "Wallpaper" uses dynamic colour; picking an accent turns that off.
 */
@Composable
fun AccentRow(setting: IntSetting, env: RowEnv) {
    val s = env.settings
    val dark = isAppDark(s)
    val canDynamic = dynamicColorAvailable()
    val usingWallpaper = canDynamic && s.dynamicColor
    val schemes = remember(dark) { AccentSeeds.map { schemeFromAccent(it.argb, dark) } }
    val context = LocalContext.current
    val wallpaper = if (canDynamic) remember(dark) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) } else null
    val changed = setting.isChanged(s)
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp)) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                TitleLine(setting.title, changed, env.advancedTag)
                Supporting(
                    when {
                        usingWallpaper -> "Using your wallpaper's colours. Pick an accent to use it instead."
                        canDynamic -> "${AccentSeeds[s.accent.coerceIn(0, AccentSeeds.lastIndex)].name}. Wallpaper takes colours from your background."
                        else -> "${AccentSeeds[s.accent.coerceIn(0, AccentSeeds.lastIndex)].name}. Wallpaper colours need Android 12 or newer."
                    },
                )
            }
            ResetButton(changed, setting.title, env.onReset)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (wallpaper != null) {
                Swatch(
                    name = "Wallpaper",
                    primary = wallpaper.primary, secondary = wallpaper.secondaryContainer, tertiary = wallpaper.tertiary,
                    selected = usingWallpaper,
                    showWallpaperIcon = true,
                ) {
                    env.haptic(HapticFeedbackType.SegmentTick)
                    env.onSettings { it.copy(dynamicColor = true) }
                }
            }
            AccentSeeds.forEachIndexed { i, seed ->
                val sc = schemes[i]
                Swatch(
                    name = seed.name,
                    primary = Color(sc.primary), secondary = Color(sc.secondaryContainer), tertiary = Color(sc.tertiary),
                    selected = !usingWallpaper && s.accent == i,
                ) {
                    env.haptic(HapticFeedbackType.SegmentTick)
                    env.onSettings { it.copy(accent = i, dynamicColor = false) }
                }
            }
        }
    }
}

@Composable
private fun Swatch(
    name: String,
    primary: Color,
    secondary: Color,
    tertiary: Color,
    selected: Boolean,
    showWallpaperIcon: Boolean = false,
    onClick: () -> Unit,
) {
    val inset by animateDpAsState(if (selected) 6.dp else 0.dp, tween(200), label = "swatch")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(56.dp)
                .border(if (selected) 2.dp else 0.dp, if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                .padding(inset),
        ) {
            Canvas(Modifier.size(56.dp - inset * 2).clip(CircleShape)) {
                val w = size.width
                val h = size.height
                drawRect(primary, size = Size(w, h / 2))
                drawRect(secondary, topLeft = Offset(0f, h / 2), size = Size(w / 2, h / 2))
                drawRect(tertiary, topLeft = Offset(w / 2, h / 2), size = Size(w / 2, h / 2))
            }
            if (selected || showWallpaperIcon) {
                Box(
                    Modifier
                        .size(24.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (selected) Icons.Filled.Check else Icons.Outlined.Wallpaper,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Text(
            name,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.LookSetting
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.TileShape

/** The look cards at the top of Appearance. Each card draws a small grid from that look's own values. */
@Composable
fun LookPicker(setting: LookSetting, env: RowEnv, onApply: (Look) -> Unit) {
    val s = env.settings
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp)) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                TitleLine(if (s.look == Look.CUSTOM) "Look: Custom" else "Look", setting.isChanged(s), env.advancedTag)
                Supporting(
                    if (s.look == Look.CUSTOM) "Your own mix. Tap a look to start again from it." else setting.summary,
                )
            }
            ResetButton(setting.isChanged(s), setting.title, env.onReset)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            items(LookPresets.all, key = { it.look }) { preset ->
                val preview = remember(preset) { LookPresets.apply(AppSettings(), preset.look) }
                LookCard(preset.title, preset.blurb, preview, selected = s.look == preset.look) { onApply(preset.look) }
            }
        }
    }
}

@Composable
private fun LookCard(title: String, blurb: String, preview: AppSettings, selected: Boolean, onClick: () -> Unit) {
    val ring by animateDpAsState(if (selected) 3.dp else 1.dp, tween(200), label = "ring")
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .width(136.dp)
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .border(ring, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape),
        ) {
            MiniGrid(preview, scale = 0.42f, modifier = Modifier.fillMaxSize().padding(10.dp))
            SelectedBadge(selected, Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
        Text(
            blurb,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun SelectedBadge(visible: Boolean, modifier: Modifier) {
    AnimatedVisibility(visible, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut(), modifier = modifier) {
        Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
        }
    }
}

/** The live preview at the top of "Grid and layout": a small phone drawn from the current settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GridPreview(settings: AppSettings) {
    val c = MaterialTheme.colorScheme
    val frame = RoundedCornerShape(22.dp)
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .width(132.dp)
                .height(224.dp)
                .clip(frame)
                .background(c.surfaceContainerLowest)
                .border(1.dp, c.outlineVariant, frame)
                .semantics { contentDescription = "Preview of the photo grid with these settings" },
        ) {
            MiniGrid(settings, scale = 0.32f, modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp))
        }
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text("Live preview", style = MaterialTheme.typography.titleMedium)
            Supporting("Follows every change below.")
            val r = SettingsRegistry
            val facts = listOf(
                r.columnsPortrait.label(settings),
                "Gap: " + r.spacing.label(settings).lowercase(),
                if (settings.tileCornerDp == 0) "Square corners" else "Corners: ${r.tileCorner.label(settings)}",
                r.tileShape.label(settings),
                "By " + r.grouping.label(settings).lowercase(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 10.dp),
            ) {
                for (f in facts) {
                    Text(
                        f,
                        style = MaterialTheme.typography.labelMedium,
                        color = c.onSecondaryContainer,
                        modifier = Modifier.background(c.secondaryContainer, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * A grid drawn from settings: columns, spacing, corner rounding, tile shape, date headers and badges. Tiles are
 * tonal stand-ins for photos. [scale] shrinks spacing and corners to match the smaller tiles.
 */
@Composable
fun MiniGrid(s: AppSettings, scale: Float, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val tiles = listOf(c.primaryContainer, c.tertiaryContainer, c.secondaryContainer, c.surfaceVariant, c.primary.copy(alpha = 0.55f), c.tertiary.copy(alpha = 0.45f))
    val header = c.onSurfaceVariant.copy(alpha = 0.55f)
    val badge = Color.White.copy(alpha = 0.92f)
    // Groups of tiles under each header: days are short, months longer, a year runs on.
    val groups = when (s.grouping) {
        Granularity.DAY -> listOf(3, 5, 2, 4, 6, 3, 5)
        Granularity.MONTH -> listOf(7, 11, 9, 12)
        Granularity.YEAR -> listOf(60)
    }
    val headerWidth = when (s.grouping) {
        Granularity.DAY -> 0.6f
        Granularity.MONTH -> 0.42f
        Granularity.YEAR -> 0.22f
    }
    // Aspect ratios for "original shape": landscape, portrait, square, panorama...
    val ratios = listOf(1.33f, 0.75f, 1f, 1.5f, 0.66f, 1.2f, 0.8f)
    Canvas(modifier) {
        val gap = (s.spacingDp * scale).dp.toPx()
        val cols = s.columnsPortrait
        val cell = (size.width - gap * (cols - 1)) / cols
        val radius = (s.tileCornerDp * scale).dp.toPx().coerceAtMost(cell / 2)
        val headerH = 4.dp.toPx()
        var y = 0f
        var n = 0
        loop@ for (count in groups) {
            if (y > size.height) break
            y += if (y == 0f) 2.dp.toPx() else 8.dp.toPx()
            drawRoundRect(header, Offset(0f, y), Size(size.width * headerWidth, headerH), CornerRadius(headerH / 2))
            y += headerH + 6.dp.toPx()
            var col = 0
            for (i in 0 until count) {
                if (y > size.height) break@loop
                val x = col * (cell + gap)
                var w = cell
                var h = cell
                var ox = 0f
                var oy = 0f
                if (s.tileShape == TileShape.ORIGINAL) {
                    val r = ratios[n % ratios.size]
                    if (r > 1) h = cell / r else w = cell * r
                    ox = (cell - w) / 2
                    oy = (cell - h) / 2
                }
                val color = tiles[(n * 7 + n / 3) % tiles.size]
                drawRoundRect(color, Offset(x + ox, y + oy), Size(w, h), CornerRadius(radius.coerceAtMost(minOf(w, h) / 2)))
                if (s.showVideoBadge && n % 5 == 2) {
                    val b = cell * 0.16f
                    val bx = x + ox + w - b * 1.6f
                    val by = y + oy + h - b * 1.6f
                    val path = Path().apply {
                        moveTo(bx, by)
                        lineTo(bx + b, by + b / 2)
                        lineTo(bx, by + b)
                        close()
                    }
                    drawPath(path, badge)
                }
                if (s.showFavoriteBadge && n % 7 == 4) {
                    val r = cell * 0.08f
                    drawCircle(badge, r, Offset(x + ox + r * 2.2f, y + oy + h - r * 2.2f))
                }
                n++
                col++
                if (col == cols) {
                    col = 0
                    y += cell + gap
                }
            }
            if (col != 0) y += cell + gap
        }
    }
}

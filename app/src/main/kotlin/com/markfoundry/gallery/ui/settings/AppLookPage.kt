package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.domain.DatePatterns
import com.markfoundry.gallery.domain.DateSkeleton
import com.markfoundry.gallery.ui.components.dot.DotDivider
import com.markfoundry.gallery.ui.components.dot.DotText
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.HeaderText
import com.markfoundry.gallery.ui.components.dot.DotHeaderContent
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.settings.SettingsIndex
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.RadioButton
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LookTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.overline
import com.markfoundry.gallery.ui.theme.toLookTokens
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One thumbnail size for every preview, so the home card and App look share Coil's memory cache. */
private const val PREVIEW_THUMB_PX = 160

/** The lead photo spans the full 220 dp preview, so it asks for a bigger thumbnail than the tiles. */
private const val PREVIEW_LEAD_PX = 640

/** The previews draw the newest dozen photos (design 5.39). */
internal const val PREVIEW_ITEMS = 12

/** A Look's tokens as the phone upright would show them. */
private fun AppSettings.previewTokens(): LookTokens = toLookTokens(landscape = false, width = WidthClass.COMPACT)

/**
 * A small, non-interactive grid drawn with [tokens] (columns, gap, corners, edge, tile shape, lead photo, badges) from
 * [items]; tonal stand-ins when the library has fewer than [PREVIEW_ITEMS]. [count] tiles are drawn, repeating the
 * photos when there are fewer, so a dense Look still fills its box. [scale] shrinks gap, corner and edge with the
 * tiles. [header] draws one date header in the Look's header style.
 */
@Composable
fun LookPreviewTiles(
    tokens: LookTokens,
    items: List<MediaItem>,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    header: Boolean = false,
    count: Int = PREVIEW_ITEMS,
) {
    val c = MaterialTheme.colorScheme
    // Dot: primary, secondary and tertiary containers are all white, so the stand-ins come from the grey ladder.
    val standIns = if (LocalUiStyle.current.isDot) {
        listOf(c.surfaceContainerHigh, c.surfaceContainerHighest, c.surfaceContainer, c.surfaceContainerHigh)
    } else {
        listOf(c.primaryContainer, c.tertiaryContainer, c.secondaryContainer, c.surfaceContainerHighest)
    }
    val real = items.size >= PREVIEW_ITEMS
    val cols = tokens.columns.coerceAtLeast(1)
    val gap = tokens.gap * scale
    val edge = tokens.gridEdge * scale
    val corner = tokens.tileCorner * scale
    BoxWithConstraints(modifier.clipToBounds().clearAndSetSemantics {}) {
        val tile: Dp = (maxWidth - edge * 2 - gap * (cols - 1)) / cols
        // Measured at full height and clipped by the box, so the last visible row is never squeezed.
        Column(
            Modifier.wrapContentHeight(Alignment.Top, unbounded = true).padding(horizontal = edge),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            // The date header keeps the screen margin where the Look's grid edge is smaller (Compact, Minimal), so it never touches the card's corner.
            if (header) {
                val inset = if (tokens.headerStyle == HeaderStyle.DOT) 0.dp else (Spacing.sectionHeaderStart - edge).coerceAtLeast(0.dp)
                Box(Modifier.padding(start = inset)) { PreviewHeader(tokens, items.firstOrNull()) }
            }
            var index = 0
            fun item(i: Int) = if (real) items[i % items.size] else null
            if (tokens.sectionLead) {
                PreviewTile(
                    item(0), standIns[0], tokens, RoundedCornerShape(corner), Modifier.fillMaxWidth().aspectRatio(1.5f),
                    px = if (scale >= 1f) PREVIEW_LEAD_PX else PREVIEW_THUMB_PX,
                )
                index = 1
            }
            while (index < count) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (col in 0 until cols) {
                        val i = index + col
                        if (i < count) {
                            PreviewTile(
                                item(i), standIns[i % standIns.size], tokens, RoundedCornerShape(corner),
                                Modifier.width(tile).aspectRatio(tokens.tileAspect),
                            )
                        }
                    }
                }
                index += cols
            }
        }
    }
}

@Composable
private fun PreviewTile(item: MediaItem?, standIn: Color, tokens: LookTokens, shape: Shape, modifier: Modifier, px: Int = PREVIEW_THUMB_PX) {
    Box(modifier.clip(shape).background(if (item == null) standIn else MaterialTheme.colorScheme.surfaceContainer)) {
        if (item != null) {
            AsyncImage(
                model = MediaThumb.of(item, px),
                contentDescription = null,
                contentScale = if (tokens.tileFit) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            val badge = when {
                item.isVideo && tokens.showVideoBadge -> Icons.Filled.PlayArrow
                item.favorite && tokens.showFavoriteBadge -> Icons.Filled.Favorite
                else -> null
            }
            if (badge != null) {
                // Black and white over photos are the only literal colours allowed (design 2.1).
                val pill = tokens.badgeStyle == com.markfoundry.gallery.settings.BadgeStyle.PILL
                Icon(
                    badge,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(if (item.isVideo) Alignment.BottomEnd else Alignment.BottomStart)
                        .padding(Spacing.xs)
                        .then(if (pill) Modifier.background(Color.Black.copy(alpha = 0.55f), CircleShape) else Modifier)
                        .size(Spacing.sm),
                )
            }
        }
    }
}

/** "Today" and the date, in the Look's header style (design 3). */
@Composable
private fun PreviewHeader(tokens: LookTokens, first: MediaItem?) {
    val zone = ZoneId.systemDefault()
    val day = first?.takenMs?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: LocalDate.now(zone)
    val locale = LocalConfiguration.current.locales[0]
    val date = day.format(DatePatterns.formatter(DateSkeleton.WEEKDAY_DAY_MONTH, locale))
    val title = if (day == LocalDate.now(zone)) "Today" else date
    val t = MaterialTheme.typography
    val c = MaterialTheme.colorScheme
    when (tokens.headerStyle) {
        HeaderStyle.STANDARD -> Column(Modifier.padding(top = Spacing.s, bottom = Spacing.xs)) {
            Text(title, style = t.titleMedium)
            if (title != date) Text(date, style = t.bodySmall, color = c.onSurfaceVariant)
        }
        HeaderStyle.COMPACT -> Row(Modifier.padding(top = Spacing.xs), verticalAlignment = Alignment.Bottom) {
            Text(date, style = t.labelLarge)
            Text("  $PREVIEW_ITEMS items", style = t.bodySmall, color = c.onSurfaceVariant)
        }
        HeaderStyle.LARGE -> Column(Modifier.padding(top = Spacing.s, bottom = Spacing.xs)) {
            Text(day.format(DatePatterns.formatter(DateSkeleton.MONTH_LONG, locale)), style = t.headlineMedium, maxLines = 1)
            Text("$PREVIEW_ITEMS photos and videos", style = t.bodyMedium, color = c.onSurfaceVariant)
        }
        HeaderStyle.OVERLINE -> Text(
            date.uppercase(locale),
            style = t.overline,
            color = c.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.s, bottom = Spacing.xs),
        )
        HeaderStyle.DOT -> DotPreviewHeader(day, today = day == LocalDate.now(zone))
    }
}

/** The Dot header in a preview: the signal dot today, the dot date, the count and the dotted rule (DESIGN-DOT 5). */
@Composable
private fun DotPreviewHeader(day: LocalDate, today: Boolean) {
    val locale = LocalConfiguration.current.locales[0]
    // The grid edge is 0 under Dot, but the header keeps its 16 dp sides (as in the grid).
    Row(Modifier.fillMaxWidth().padding(start = Spacing.m, end = Spacing.m, top = Spacing.s, bottom = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        DotHeaderContent(HeaderText(day.format(DatePatterns.formatter(DateSkeleton.DAY_MONTH, locale)).uppercase(), "$PREVIEW_ITEMS", now = today))
    }
}

/** The Dot Look card's header: the day in the smallest dot type, white on black, and a dotted rule to the end. */
@Composable
private fun DotCardHeader(first: MediaItem?) {
    val zone = ZoneId.systemDefault()
    val day = first?.takenMs?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: LocalDate.now(zone)
    // Decoration: the card itself says "Dot, 5 of 5".
    Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        DotText(day.dayOfMonth.toString(), DotType.min, color = Color.White)
        DotDivider(Modifier.weight(1f), color = Color.White.copy(alpha = DOT_CARD_RULE_ALPHA))
    }
}

private const val DOT_CARD_RULE_ALPHA = 0.5f

/**
 * The App look card on the home screen (design 5.38): four live previews at each Look's tokens, the current one
 * ringed; a tap applies at once. The title row opens the App look page.
 */
@Composable
fun HomeLookCard(s: AppSettings, items: List<MediaItem>, onApply: (Look) -> Unit, onOpen: () -> Unit, highlight: Boolean) {
    val c = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    RowSurface(GalleryShape.l, highlight = highlight) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Open App look", onClick = onOpen)
                .padding(start = Spacing.m, end = Spacing.s, top = Spacing.sm, bottom = Spacing.xs)
                .semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("App look", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            RollingText(SettingsIndex.lookName(s), MaterialTheme.typography.labelLarge, c.primary)
            Chevron()
        }
        // Five equal previews while the longest Look name fits its share; wider previews that scroll when it does not (large text).
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val labelStyle = MaterialTheme.typography.labelMedium
        val padPx = with(density) { Spacing.xs.roundToPx() } * 2
        val widest = remember(labelStyle, density, measurer) {
            LookPresets.all.maxOf { measurer.measure(it.title, labelStyle, maxLines = 1).size.width } + padPx
        }
        val scroll = rememberScrollState()
        val gapPx = with(density) { Spacing.s.roundToPx() }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(start = Spacing.sm, end = Spacing.sm, bottom = Spacing.sm)) {
            val tilePx = StripLayout.lookTileWidth(constraints.maxWidth, gapPx, LookPresets.all.size, widest)
            val chosen = LookPresets.all.indexOfFirst { it.look == s.look }
            LaunchedEffect(chosen, tilePx) {
                if (tilePx != null && chosen >= 0 && scroll.maxValue > 0) {
                    scroll.scrollTo(StripLayout.scrollTarget(scroll.value, constraints.maxWidth, chosen * (tilePx + gapPx), tilePx, scroll.maxValue))
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (tilePx != null) Modifier.horizontalScroll(scroll) else Modifier)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                LookPresets.all.forEachIndexed { i, preset ->
                    val selected = s.look == preset.look
                    val tokens = remember(preset) { LookPresets.apply(AppSettings(), preset.look).previewTokens() }
                    val interaction = remember { MutableInteractionSource() }
                    // The ring moves between previews instead of jumping (design 7.8).
                    val ring by animateDpAsState(if (selected) SettingsDimens.ring else 1.dp, motion.spatialFast(), label = "ring")
                    // The Dot card is black in both themes, so its selection ring is white (DESIGN-DOT 5).
                    val selectedRing = if (preset.look == Look.DOT) Color.White else c.primary
                    val ringColour by animateColorAsState(if (selected) selectedRing else c.outlineVariant, motion.effects(), label = "ringColour")
                    Column(
                        Modifier
                            .then(if (tilePx != null) Modifier.width(with(density) { tilePx.toDp() }) else Modifier.weight(1f))
                            .pressScale(interaction)
                            .clip(GalleryShape.m)
                            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton) { onApply(preset.look) }
                            .padding(vertical = Spacing.xs)
                            .semantics(mergeDescendants = true) { contentDescription = "${preset.title}, ${i + 1} of ${LookPresets.all.size}" },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val shape = RoundedCornerShape(Corners.well)
                        // The Dot card is always black, with a dot date and a dotted rule above its tiles (DESIGN-DOT 5).
                        val dotCard = preset.look == Look.DOT
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(SettingsDimens.lookPreviewHeight)
                                .clip(shape)
                                .background(if (dotCard) Color.Black else c.surface)
                                .border(ring.coerceAtLeast(1.dp), ringColour, shape)
                                .padding(Spacing.xs),
                        ) {
                            if (dotCard) {
                                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                    DotCardHeader(items.firstOrNull())
                                    LookPreviewTiles(tokens, items, Modifier.weight(1f), scale = 0.35f, count = PREVIEW_ITEMS * 3)
                                }
                            } else {
                                LookPreviewTiles(tokens, items, scale = 0.35f, count = PREVIEW_ITEMS * 3)
                            }
                        }
                        val label by animateColorAsState(if (selected) c.onSurface else c.onSurfaceVariant, motion.effects(), label = "label")
                        Text(
                            preset.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Spacing.xs),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The parts of a Look that cannot tween (columns, tile shape, headers, lead photo, badges): when one changes the
 * preview cross-fades. Gap, corners and edge already animate in the theme, so they are left out of the key.
 */
internal fun LookTokens.structure(): LookTokens = copy(gap = 0.dp, tileCorner = 0.dp, gridEdge = 0.dp, albumCorner = 0.dp)

/**
 * The 220 dp live preview at the top of App look: the newest photos with the current, animating tokens. A change the
 * theme cannot tween cross-fades the old grid into the new one, never a hard cut (design 7.8).
 */
@Composable
fun LookPreviewCard(s: AppSettings, items: List<MediaItem>) {
    val live = LocalLookTokens.current.copy(columns = s.columnsPortrait)
    val shape = containerShape(GalleryShape.l)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .height(SettingsDimens.previewHeight)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .semantics { contentDescription = "Preview of the photo grid with these settings" },
    ) {
        Crossfade(live.structure(), animationSpec = LocalMotion.current.effectsSlow(), label = "lookPreview") { shape ->
            val tokens = shape.copy(gap = live.gap, tileCorner = live.tileCorner, gridEdge = live.gridEdge)
            LookPreviewTiles(tokens, items, header = true, modifier = Modifier.padding(vertical = Spacing.s), count = PREVIEW_ITEMS * 2)
        }
    }
}

/** The radio list of Looks with Custom last (design 5.39). Rows are their own segmented group. */
@Composable
fun LookChoices(s: AppSettings, onApply: (Look) -> Unit, highlight: Boolean) {
    val rows = LookPresets.all.map { Triple(it.look, it.title, it.blurb) } + Triple(
        Look.CUSTOM, "Custom", if (s.look == Look.CUSTOM) "Based on ${LookPresets.of(s.lookBase)?.title ?: "Classic"}" else "Change anything below to make your own",
    )
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        rows.forEachIndexed { i, (look, title, blurb) ->
            val selected = s.look == look
            val enabled = look != Look.CUSTOM || selected
            val interaction = remember { MutableInteractionSource() }
            // Dot: an outlined group, which a scaling row would break apart (as in RowSurface).
            RowSurface(segmentShape(i, rows.size), if (LocalUiStyle.current.isDot) Modifier else Modifier.pressScale(interaction), highlight = highlight && selected) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = selected, enabled = enabled, interactionSource = interaction, indication = ripple(), role = Role.RadioButton) { onApply(look) }
                        .padding(horizontal = Spacing.xs, vertical = Spacing.xs)
                        .alpha(enabledAlpha(enabled)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(Spacing.sm))
                    Column(Modifier.weight(1f).padding(end = Spacing.sm)) {
                        Text(title, style = MaterialTheme.typography.bodyLarge)
                        RollingText(blurb, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant, maxLines = Int.MAX_VALUE)
                    }
                }
            }
        }
    }
}

/**
 * Under the Looks: in Simple mode an offer to show the fine-tune controls; in Advanced, when the look is Custom, the
 * tonal "Reset to {preset}" button.
 */
@Composable
fun LookFooter(s: AppSettings, advanced: Boolean, onAdvanced: () -> Unit, onApply: (Look) -> Unit) {
    val motion = LocalMotion.current
    val base = LookPresets.of(s.lookBase) ?: LookPresets.of(Look.CLASSIC)!!
    val shown = when {
        !advanced -> "fine-tune"
        s.look == Look.CUSTOM -> base.title
        else -> ""
    }
    // The offer and the reset button fade and resize into each other as the mode or the look changes.
    AnimatedContent(
        shown,
        transitionSpec = { (fadeIn(motion.effects()) togetherWith fadeOut(motion.effects())).using(sizeTransform(motion)) },
        label = "lookFooter",
    ) { state ->
        when (state) {
            "fine-tune" -> TextButton(onClick = onAdvanced) {
                Icon(Icons.Outlined.Tune, contentDescription = null)
                Text(dotCase("Fine-tune columns, gap, corners and more"), modifier = Modifier.padding(start = Spacing.s))
            }
            "" -> Box(Modifier.fillMaxWidth())
            else -> FilledTonalButton(onClick = { onApply(base.look) }, modifier = Modifier.padding(top = Spacing.s)) { Text(dotCase("Reset to $state")) }
        }
    }
}

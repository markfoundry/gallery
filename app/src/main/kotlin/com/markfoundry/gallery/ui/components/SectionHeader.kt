package com.markfoundry.gallery.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CalendarViewDay
import androidx.compose.material.icons.outlined.CalendarViewMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.EditCalendar
import androidx.compose.material.icons.outlined.North
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material.icons.outlined.South
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.VerticalAlignBottom
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.domain.HeaderText
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.settings.SettingsIndex
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.components.dot.DotDivider
import com.markfoundry.gallery.ui.components.dot.DotHeaderContent
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.FullReveal
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.HeaderSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.overline

/** Paddings of each header style (design section 3), in dp. */
internal data class HeaderPadding(val top: Dp, val bottom: Dp, val start: Dp)

/**
 * The fixed height of a section header in each style: its paddings plus one line of each text style it uses, so the
 * grid's geometry knows it without measuring. Titles are one line with an ellipsis, so text can never outgrow it.
 */
internal object HeaderMetrics {
    /** COMPACT's date is labelLarge at 13 sp. */
    private val COMPACT_TITLE_SIZE: TextUnit = 13.sp

    fun padding(style: HeaderStyle): HeaderPadding = when (style) {
        HeaderStyle.STANDARD -> HeaderPadding(Spacing.sectionHeaderTop, Spacing.sectionHeaderBottom, Spacing.sectionHeaderStart)
        HeaderStyle.COMPACT -> HeaderPadding(Spacing.s, HeaderSizes.compactBottom, Spacing.sm)
        HeaderStyle.LARGE -> HeaderPadding(HeaderSizes.largeTop, HeaderSizes.largeBottom, HeaderSizes.largeStart)
        HeaderStyle.OVERLINE -> HeaderPadding(Spacing.m, Spacing.s, Spacing.m)
        HeaderStyle.DOT -> HeaderPadding(DotHeaderTop, Spacing.sm, Spacing.m)
    }

    fun titleStyle(style: HeaderStyle, typography: Typography, serif: Boolean): TextStyle = when (style) {
        HeaderStyle.STANDARD -> typography.titleMedium
        HeaderStyle.COMPACT -> typography.labelLarge.copy(fontSize = COMPACT_TITLE_SIZE)
        HeaderStyle.LARGE -> typography.displaySmall.let { if (serif) it.copy(fontFamily = FontFamily.Serif) else it }
        HeaderStyle.OVERLINE -> typography.overline
        // Only when the dots fall back to text (other scripts, very large or bold text): DESIGN-DOT 3.2 and risk 2.
        HeaderStyle.DOT -> typography.titleMedium.copy(fontFamily = FontFamily.Monospace)
    }

    fun subtitleStyle(style: HeaderStyle, typography: Typography): TextStyle =
        if (style == HeaderStyle.LARGE) typography.bodyMedium else typography.bodySmall

    fun heightPx(style: HeaderStyle, density: Density, typography: Typography): Int = with(density) {
        val p = padding(style)
        val title = line(titleStyle(style, typography, serif = false))
        val text = when (style) {
            HeaderStyle.LARGE -> title + line(subtitleStyle(style, typography))
            HeaderStyle.OVERLINE -> title
            // Room for the dot date at its capped scale and for the text it falls back to, so the grid never re-measures.
            HeaderStyle.DOT -> maxOf(title, line(subtitleStyle(style, typography)), DotType.header.heightPx(density))
            else -> maxOf(title, line(subtitleStyle(style, typography)))
        }
        (p.top.toPx() + p.bottom.toPx() + text).toInt() + 1
    }

    private fun Density.line(style: TextStyle): Float =
        if (style.lineHeight.isSpecified) style.lineHeight.toPx() else style.fontSize.toPx() * 1.3f
}

private val CircleStroke = HeaderSizes.selectRingStroke
private val DotHeaderTop = HeaderSizes.dotTop
private val HeaderEnd = Spacing.sm

/**
 * One section header in the Look's [style]: STANDARD "Today  Thu, 24 Dec", COMPACT "24 Dec 2026  14", LARGE a
 * display-size title over a summary line, OVERLINE small capitals. In selection mode a 22 dp circle at the end shows
 * whether the whole section is selected; the grid's own gesture handler takes the taps, so this draws only.
 * [menu] is drawn anchored to the header (the long-press grouping menu).
 */
@Composable
internal fun SectionHeader(
    text: HeaderText,
    style: HeaderStyle,
    serif: Boolean,
    height: Dp,
    selecting: Boolean,
    sectionSelected: Boolean,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit = {},
    menu: @Composable () -> Unit = {},
    reveal: () -> Float = FullReveal,
) {
    val typography = MaterialTheme.typography
    val scheme = MaterialTheme.colorScheme
    val pad = HeaderMetrics.padding(style)
    Box(
        contentAlignment = Alignment.BottomStart,
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .semantics(mergeDescendants = true) {
                heading()
                if (selecting) {
                    stateDescription = if (sectionSelected) "Section selected" else "Section not selected"
                    onClick(label = if (sectionSelected) "Deselect this day" else "Select this day") { onToggle(); true }
                }
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = pad.start, end = HeaderEnd, bottom = pad.bottom),
        ) {
            val title = HeaderMetrics.titleStyle(style, typography, serif)
            when (style) {
                HeaderStyle.LARGE -> Column(Modifier.weight(1f)) {
                    Text(text.title, style = title, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (text.subtitle != null) {
                        Text(
                            text.subtitle,
                            style = HeaderMetrics.subtitleStyle(style, typography),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                HeaderStyle.OVERLINE -> Text(
                    text.title,
                    style = title,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                HeaderStyle.DOT -> Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { DotHeaderContent(text, reveal) }
                else -> Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        text.title,
                        style = title,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.alignByBaseline().weight(1f, fill = false),
                    )
                    if (text.subtitle != null) {
                        Text(
                            text.subtitle,
                            style = HeaderMetrics.subtitleStyle(style, typography),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                }
            }
            SelectCircle(visible = selecting, selected = sectionSelected)
        }
        menu()
    }
}

/** The header's select-all circle: an outlined ring, or filled `primary` with a check once the whole section is selected. */
@Composable
private fun SelectCircle(visible: Boolean, selected: Boolean) {
    val motion = LocalMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = 0.6f),
        exit = fadeOut(motion.effectsFast()) + scaleOut(motion.spatialFast(), targetScale = 0.6f),
    ) {
        val scheme = MaterialTheme.colorScheme
        val fill by animateColorAsState(if (selected) scheme.primary else scheme.primary.copy(alpha = 0f), motion.effects(), label = "sectionFill")
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(start = Spacing.s)
                .size(CheckSize)
                .background(fill, GalleryShape.full)
                .then(
                    when {
                        selected -> Modifier
                        LocalUiStyle.current.isDot -> Modifier.dottedBorder(scheme.outline, GalleryShape.full)
                        else -> Modifier.border(CircleStroke, scheme.outline, GalleryShape.full)
                    },
                ),
        ) {
            // The check pops in from half size, like a tile's (design 7.5).
            AnimatedVisibility(
                visible = selected,
                enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = 0.5f),
                exit = fadeOut(motion.effectsFast()),
            ) {
                Icon(tickIcon(), contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(Spacing.m))
            }
        }
    }
}

internal fun SortKey.label(): String = when (this) {
    SortKey.TAKEN -> "Date taken"
    SortKey.ADDED -> "Date added"
    SortKey.MODIFIED -> "Date changed"
    SortKey.NAME -> "Name"
    SortKey.SIZE -> "Size"
}

private fun SortKey.icon(): ImageVector = when (this) {
    SortKey.TAKEN -> Icons.Outlined.PhotoCamera
    SortKey.ADDED -> Icons.Outlined.CalendarMonth
    SortKey.MODIFIED -> Icons.Outlined.EditCalendar
    SortKey.NAME -> Icons.Outlined.SortByAlpha
    SortKey.SIZE -> Icons.Outlined.DataUsage
}

/** Order labels that read naturally for the key: dates newest/oldest, names A to Z, sizes largest/smallest. */
internal fun orderLabel(key: SortKey, descending: Boolean): String = when (key) {
    SortKey.NAME -> if (descending) "Z to A" else "A to Z"
    SortKey.SIZE -> if (descending) "Largest first" else "Smallest first"
    else -> if (descending) "Newest first" else "Oldest first"
}

/** "Group by day", "Group by month", "Group by year" (design 5.4). */
internal fun groupLabel(g: Granularity): String = when (g) {
    Granularity.DAY -> "Group by day"
    Granularity.MONTH -> "Group by month"
    Granularity.YEAR -> "Group by year"
}

private fun Granularity.icon(): ImageVector = when (this) {
    Granularity.DAY -> Icons.Outlined.CalendarViewDay
    Granularity.MONTH -> Icons.Outlined.CalendarViewMonth
    Granularity.YEAR -> Icons.Outlined.DateRange
}

private val MenuWidth = HeaderSizes.menuWidth

/** The pages of the header menu. */
private enum class MenuPage { MAIN, SORT, DIRECTION }

/**
 * The long-press menu on a header (design 5.4): "Group by day / month / year", then "Sort..." which turns the same
 * menu into the sort keys and the order, and "Scroll direction..." (top to bottom, or bottom to top like iPhone).
 * Every choice applies at once, so the grid behind it changes as you pick; a new direction also closes the menu, as
 * the grid reorders under it.
 */
@Composable
internal fun HeaderMenu(
    expanded: Boolean,
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    var page by remember(expanded) { mutableStateOf(MenuPage.MAIN) }
    val motion = LocalMotion.current
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        AnimatedContent(
            targetState = page,
            transitionSpec = { (fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast())).using(SizeTransform(clip = true)) },
            label = "headerMenu",
        ) { shown ->
            Column(Modifier.widthIn(min = MenuWidth)) {
                when (shown) {
                    MenuPage.MAIN -> {
                        for (g in Granularity.entries) {
                            Choice(groupLabel(g), g.icon(), settings.grouping == g) {
                                onSettings { it.copy(grouping = g) }
                                onDismiss()
                            }
                        }
                        MenuDivider(Modifier.padding(vertical = Spacing.xs))
                        DropdownMenuItem(
                            text = { Text("Sort...") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = null) },
                            onClick = { page = MenuPage.SORT },
                        )
                        DropdownMenuItem(
                            text = { Text("Scroll direction...") },
                            leadingIcon = { Icon(Icons.Outlined.SwapVert, contentDescription = null) },
                            onClick = { page = MenuPage.DIRECTION },
                        )
                    }
                    MenuPage.SORT -> {
                        SubPageTitle("Sort by") { page = MenuPage.MAIN }
                        for (key in SortKey.entries) {
                            Choice(key.label(), key.icon(), settings.sortKey == key) { onSettings { it.copy(sortKey = key) } }
                        }
                        MenuDivider(Modifier.padding(vertical = Spacing.xs))
                        for (descending in listOf(true, false)) {
                            Choice(
                                orderLabel(settings.sortKey, descending),
                                if (descending) Icons.Outlined.South else Icons.Outlined.North,
                                settings.sortDescending == descending,
                            ) { onSettings { it.copy(sortDescending = descending) } }
                        }
                    }
                    MenuPage.DIRECTION -> {
                        SubPageTitle("Scroll direction") { page = MenuPage.MAIN }
                        for (d in GridDirection.entries) {
                            Choice(
                                directionLabel(d),
                                if (d == GridDirection.BOTTOM_UP) Icons.Outlined.VerticalAlignBottom else Icons.Outlined.VerticalAlignTop,
                                settings.gridDirection == d,
                                line = SettingsIndex.directionLine(d, settings.sortKey, settings.sortDescending),
                            ) {
                                onSettings { it.copy(gridDirection = d) }
                                onDismiss()
                            }
                        }
                    }
                }
            }
        }
    }
}

/** "Top to bottom" / "Bottom to top", as Settings > Grid names them. */
internal fun directionLabel(d: GridDirection): String =
    SettingsRegistry.gridDirection.options.first { it.value == d }.label

/** A rule between the menu's groups: Material's line, or under Dot a row of dots (DESIGN-DOT 4). */
@Composable
private fun MenuDivider(modifier: Modifier) {
    if (LocalUiStyle.current.isDot) DotDivider(modifier.padding(horizontal = Spacing.m)) else HorizontalDivider(modifier)
}

/** The tick of a chosen menu row or header circle: Outlined under Dot (DESIGN-DOT 3.4), Filled otherwise. */
@Composable
private fun tickIcon(): ImageVector = if (LocalUiStyle.current.isDot) Icons.Outlined.Check else Icons.Filled.Check

/** A sub-page's first line: its title, with back to the main page. */
@Composable
private fun SubPageTitle(title: String, onBack: () -> Unit) {
    DropdownMenuItem(
        text = { Text(title, style = MaterialTheme.typography.titleSmall) },
        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") },
        onClick = onBack,
    )
    MenuDivider(Modifier.padding(bottom = Spacing.xs))
}

@Composable
private fun Choice(text: String, icon: ImageVector, selected: Boolean, line: String? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    DropdownMenuItem(
        text = {
            if (line == null) {
                Text(text)
            } else {
                Column(Modifier.padding(vertical = Spacing.s)) {
                    Text(text)
                    Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        },
        leadingIcon = { Icon(icon, contentDescription = null, tint = if (selected) scheme.primary else scheme.onSurfaceVariant) },
        trailingIcon = {
            if (selected) Icon(tickIcon(), contentDescription = null, tint = scheme.primary) else Spacer(Modifier.width(Spacing.l))
        },
        onClick = { if (!selected) onClick() },
        // TalkBack says "selected" from the state, not from the check mark.
        modifier = Modifier.semantics { this.selected = selected },
    )
}

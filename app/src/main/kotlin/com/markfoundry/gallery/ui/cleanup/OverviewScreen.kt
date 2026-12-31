package com.markfoundry.gallery.ui.cleanup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.components.dot.DotCounter
import com.markfoundry.gallery.ui.components.dot.DotLoader
import com.markfoundry.gallery.ui.components.dot.DotProgress
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.LinearWavyProgressIndicator
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.data.CleanupEngine
import com.markfoundry.gallery.data.CleanupReport
import com.markfoundry.gallery.perf.rememberScanStatusLine
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.components.DISABLED_ALPHA
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.LocalToolCardIsRow
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.drives.rememberOpenedStore
import com.markfoundry.gallery.ui.freeup.FreeUpToolCard
import com.markfoundry.gallery.ui.freeup.rememberFreeUpCardStatus
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionEasing
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.delay

/**
 * Cleanup overview (design 5.34): a summary card with what could be freed, one bar segment per category and the
 * promise that nothing goes without review; then one row per category. While a first analysis runs every unfinished
 * row says "Checking…" over a small wavy progress and the total says "Checking your library"; rows open as their
 * category finishes. A category with nothing stays, dimmed, "Nothing found". Opening this deletes and selects nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CleanupOverviewScreen(
    report: CleanupReport?,
    rows: List<OverviewRow>,
    running: Boolean,
    error: Boolean,
    onOpen: (CleanupKind) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    // heicconv: tool cards under the categories ("Save space: JPG to HEIC").
    tools: @Composable () -> Unit = {},
    // freeup: the "Free up space" card, above the other tool cards.
    onOpenFreeUp: (() -> Unit)? = null,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val complete = report?.complete == true
    // The card's line is read here, for the screen, so scrolling the card in and out of the list does not read the library again.
    val freeUpStatus by rememberFreeUpCardStatus(enabled = onOpenFreeUp != null)
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                PushedTopBar("Cleanup", onBack, scroll)
                // Loading rule 3 (5.46): a rescan behind a shown result longer than 400 ms gets a 2 dp line.
                RescanLine(running && complete)
            }
        },
    ) { padding ->
        val motion = LocalMotion.current
        val body = when {
            error && !complete -> Body.ERROR
            CleanupOverview.nothingAtAll(report) -> Body.NOTHING
            else -> Body.LIST
        }
        AnimatedContent(body, transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) }, label = "overview") { shown ->
            OverviewBody(shown, report, rows, padding, onOpen, onRetry, tools, onOpenFreeUp, freeUpStatus)
        }
    }
}

private enum class Body { ERROR, NOTHING, LIST }

@Composable
private fun OverviewBody(
    body: Body,
    report: CleanupReport?,
    rows: List<OverviewRow>,
    padding: PaddingValues,
    onOpen: (CleanupKind) -> Unit,
    onRetry: () -> Unit,
    tools: @Composable () -> Unit,
    onOpenFreeUp: (() -> Unit)?,
    freeUpStatus: String?,
) {
    when (body) {
        // The tool cards need nothing of the analysis: they stay reachable when it could not finish, and when there is nothing to clean up.
        // They lead, so the card for freeing space is not read as an afterthought to "Nothing to clean up".
        Body.ERROR -> Column(Modifier.padding(padding)) {
            Box(Modifier.padding(start = Spacing.screenMargin, end = Spacing.screenMargin, top = Spacing.s)) { ToolCards(onOpenFreeUp, freeUpStatus, tools) }
            EmptyState(
                Icons.Outlined.ErrorOutline,
                "Could not finish checking",
                Modifier.weight(1f).appear(),
                actionLabel = "Try again",
                onAction = onRetry,
                tone = EmptyTone.ERROR,
            )
        }
        Body.NOTHING -> Column(Modifier.padding(padding)) {
            Box(Modifier.padding(start = Spacing.screenMargin, end = Spacing.screenMargin, top = Spacing.s)) { ToolCards(onOpenFreeUp, freeUpStatus, tools) }
            EmptyState(
                Icons.Outlined.CheckCircle,
                "Nothing to clean up",
                Modifier.weight(1f).appear(),
                body = "No duplicates, similar shots or large files found.",
            )
        }
        Body.LIST -> LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.screenMargin,
                end = Spacing.screenMargin,
                top = padding.calculateTopPadding(),
                bottom = barClearance() + Spacing.m,
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
        ) {
            item(key = "summary", contentType = "summary") {
                SummaryCard(report, Modifier.padding(bottom = Spacing.groupGap - Spacing.groupItemGap))
            }
            itemsIndexed(rows, key = { _, r -> r.kind.name }, contentType = { _, _ -> "row" }) { i, row ->
                CategoryRow(row, segmentShape(i, rows.size), onClick = { onOpen(row.kind) })
            }
            // heicconv
            item(key = "tools", contentType = "tools") {
                Column {
                    GroupLabel(TOOLS_LABEL)
                    ToolCards(onOpenFreeUp, freeUpStatus, tools)
                }
            }
        }
    }
}

/**
 * The cards under the categories: "Free up space" (freeup), then the tools of the other builders ("Save space: JPG to HEIC"). They are rows
 * that open a page, like the categories above them, so they end in the chevron too. With no drive backup the Free up card says so
 * ([CleanupOverview.freeUpLine]) where its own line has nothing to say.
 */
@Composable
private fun ToolCards(onOpenFreeUp: (() -> Unit)?, freeUpStatus: String?, tools: @Composable () -> Unit) {
    val backup = rememberOpenedStore(BackupStores::config)?.flow?.collectAsStateWithLifecycle()?.value
    CompositionLocalProvider(LocalToolCardIsRow provides true) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
            if (onOpenFreeUp != null) FreeUpToolCard(onOpenFreeUp, CleanupOverview.freeUpLine(freeUpStatus, backup))
            tools()
        }
    }
}

/** A 2 dp line under the bar, only once the work has taken 400 ms (5.46). */
@Composable
private fun RescanLine(working: Boolean) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(working) {
        if (working) {
            delay(RESCAN_LINE_AFTER_MS)
            shown = true
        } else {
            shown = false
        }
    }
    AnimatedVisibility(shown, enter = fadeIn(LocalMotion.current.effects()), exit = fadeOut(LocalMotion.current.effects())) {
        if (LocalUiStyle.current.isDot) {
            DotProgress(null, Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(Spacing.xs / 2), color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

private const val RESCAN_LINE_AFTER_MS = 400L

/** Over the rows that open another tool (Free up space, the HEIC converter), which are not lists to review. */
private const val TOOLS_LABEL = "More ways to save space"

/**
 * "You could free up to 6.2 GB" (5.34): what the default selections remove (duplicate copies), keepers never; when
 * nothing is pre-selected, "Found to review" and everything found ([CleanupReport.total]). It counts up once (400 ms)
 * when the analysis ends and rolls when it changes later.
 */
@Composable
private fun SummaryCard(report: CleanupReport?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val hero = CleanupOverview.hero(report)
    val checking = hero.checking
    val total = hero.bytes
    val spoken = hero.spoken()
    // Dot: no fill and a 28 dp outline (the border below is the outline); Standard is tonal with 20 dp corners.
    Surface(
        color = containerFill(scheme.surfaceContainerLow),
        shape = containerShape(GalleryShape.l),
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier
                .padding(Spacing.cardPadding)
                .animateContentSize(LocalMotion.current.spatial())
                .clearAndSetSemantics { contentDescription = spoken },
        ) {
            Text(hero.lead, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            val motion = LocalMotion.current
            AnimatedContent(
                targetState = checking,
                transitionSpec = { fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = APPEAR_FROM) togetherWith fadeOut(motion.effectsFast()) + scaleOut(motion.spatial(), targetScale = APPEAR_FROM) },
                contentAlignment = Alignment.CenterStart,
                label = "total",
            ) { busy ->
                if (busy && LocalUiStyle.current.isDot) {
                    // Dot: the loader and a mono label, not a headline.
                    Row(Modifier.padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DotSizes.gap)) {
                        DotLoader()
                        Text(dotCase("Checking your library"), style = MaterialTheme.typography.labelLarge)
                    }
                } else if (busy) {
                    Text(
                        "Checking your library",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(vertical = Spacing.xs),
                    )
                } else {
                    CountingSize(total)
                }
            }
            // Why a check that has not moved is waiting ("Waiting: Smart search is scanning", "Paused: phone is warm").
            if (checking) rememberScanStatusLine(CleanupEngine.JOB)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            // What else could go beyond the number above it, each item counted once: the bar draws each list's own total, and lists that overlap add up to more than this.
            hero.moreLine()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs)) }
            val segments = CleanupOverview.segments(report)
            val barPad = Modifier.padding(top = Spacing.sm + Spacing.xs / 2, bottom = Spacing.s + Spacing.xs / 2)
            if (LocalUiStyle.current.isDot) DotSegmentRows(segments, barPad) else SegmentBar(segments, barPad)
            Text(
                Hero.PROMISE,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

private const val APPEAR_FROM = 0.96f

/** The total in displaySmall with tabular figures, counting up from 0 the first time (7.8), then rolling to new values. */
@Composable
private fun CountingSize(bytes: Long) {
    val motion = LocalMotion.current
    // Dot: the total in hero dot type with ghost dots; it swaps column by column instead of counting (7.D2).
    if (LocalUiStyle.current.isDot) {
        DotCounter(CleanupFormat.size(bytes), DotType.hero, ghost = true, fallback = MaterialTheme.typography.displaySmall)
        return
    }
    var counted by rememberSaveable { mutableStateOf(false) }
    val shown = remember { Animatable(if (counted || motion.reduced) bytes.toFloat() else 0f) }
    LaunchedEffect(bytes) {
        if (motion.reduced) shown.snapTo(bytes.toFloat()) else shown.animateTo(bytes.toFloat(), tween(COUNT_MS, easing = MotionEasing.emphasized))
        counted = true
    }
    // The exact value once settled; the float only drives the count.
    val text = if (shown.isRunning) CleanupFormat.size(shown.value.toLong()) else CleanupFormat.size(bytes)
    Text(text, style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = TABULAR), maxLines = 1)
}

/** Design 5.34: "The total counts up once when analysis ends (400 ms)". */
private const val COUNT_MS = 400

/**
 * The 14 dp bar with one segment per category in proportion, in the five category colours, 2 dp apart, rounded at
 * the ends. Segments grow from the start when they first appear and re-balance with the spatial spring as categories
 * finish. Decorative (the rows carry the numbers).
 */
@Composable
private fun SegmentBar(segments: List<Pair<CleanupKind, Long>>, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val scheme = MaterialTheme.colorScheme
    val sum = segments.sumOf { it.second }.coerceAtLeast(1L)
    val fractions = CleanupKind.entries.map { kind ->
        val target = segments.firstOrNull { it.first == kind }?.second?.toFloat()?.div(sum) ?: 0f
        animateFloatAsState(target, motion.spatial(), label = "segment").value
    }
    val grow = remember { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(segments.isNotEmpty()) { if (segments.isNotEmpty()) grow.animateTo(1f, motion.spatial()) }
    val track = scheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(CleanupSpec.barHeight).clearAndSetSemantics {}) {
        val r = size.height / 2
        val clip = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))) }
        clipPath(clip) {
            drawRect(track)
            val shown = fractions.count { it > MIN_FRACTION }
            val gap = CleanupSpec.barGap.toPx()
            val usable = (size.width - gap * (shown - 1).coerceAtLeast(0)) * grow.value
            val rtl = layoutDirection == LayoutDirection.Rtl
            var x = 0f
            CleanupKind.entries.forEachIndexed { i, kind ->
                val w = usable * fractions[i]
                if (fractions[i] <= MIN_FRACTION) return@forEachIndexed
                val left = if (rtl) size.width - x - w else x
                drawRect(CleanupSpec.colorOf(kind, scheme), Offset(left, 0f), Size(w, size.height))
                x += w + gap
            }
        }
    }
}

private const val MIN_FRACTION = 0.001f

/**
 * Dot: the five-colour bar as one grey dot row per category, told apart by name, not hue (DESIGN-DOT 5, "Cleanup"). The names share one
 * column as wide as the longest of them, so the dot rows line up and no name is ever broken; when that column would take more than half
 * the card (large text) each name sits above its own dot row instead ([DotLegend.stacked]).
 */
@Composable
private fun DotSegmentRows(segments: List<Pair<CleanupKind, Long>>, modifier: Modifier = Modifier) {
    val sum = segments.sumOf { it.second }.coerceAtLeast(1L)
    val ink = MaterialTheme.colorScheme.onSurface
    val style = MaterialTheme.typography.labelSmall
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.clearAndSetSemantics {}) {
        val names = segments.map { it.first.title.uppercase() }
        val widest = remember(names, style, measurer) { names.maxOfOrNull { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width } ?: 0 }
        val gap = with(density) { Spacing.s.roundToPx() }
        val stacked = DotLegend.stacked(widest, constraints.maxWidth, gap)
        Column(verticalArrangement = Arrangement.spacedBy(if (stacked) Spacing.s else Spacing.xs)) {
            for ((i, segment) in segments.withIndex()) {
                val fraction = segment.second.toFloat() / sum
                val name = @Composable { Text(names[i], style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false) }
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        name()
                        DotProgress({ fraction }, Modifier.fillMaxWidth(), lit = ink, head = ink)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        Box(Modifier.width(with(density) { widest.toDp() })) { name() }
                        DotProgress({ fraction }, Modifier.weight(1f), lit = ink, head = ink)
                    }
                }
            }
        }
    }
}

/**
 * One category (5.34): an 8 x 40 dp colour key, the name, "{count}, {size}", two 44 dp previews and a chevron; 72 dp.
 * Checking: "Checking…" over a small wavy progress (flat under reduced motion), not tappable. Nothing found: only the colour key
 * is dimmed and the name is in the quieter text colour, so the row reads as "none", not as switched off or broken.
 */
@Composable
private fun CategoryRow(row: OverviewRow, shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val ready = row.status == RowStatus.READY
    val dim by animateFloatAsState(if (row.status == RowStatus.EMPTY) DISABLED_ALPHA else 1f, motion.effects(), label = "dim")
    val interaction = remember { MutableInteractionSource() }
    val spoken = row.spoken()
    // Dot: one outlined group (no fill, the group's outline and a dotted divider above each row), and no category hue.
    val dot = LocalUiStyle.current.isDot
    Surface(
        onClick = onClick,
        enabled = ready,
        shape = if (dot) shape.forDot() else shape,
        color = if (dot) Color.Transparent else scheme.surfaceContainer,
        interactionSource = interaction,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (dot) Modifier.dotSegmentOutline(shape) else Modifier)
            .pressScale(interaction)
            .semantics(mergeDescendants = true) {
                contentDescription = spoken
                if (ready) role = Role.Button
            },
    ) {
        Row(
            Modifier
                .heightIn(min = CleanupSpec.overviewRow)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.listItemHorizontal),
        ) {
            if (!dot) {
                Box(
                    Modifier
                        .size(CleanupSpec.keyWidth, CleanupSpec.keyHeight)
                        .alpha(dim)
                        .background(CleanupSpec.colorOf(row.kind, scheme), RoundedCornerShape(Spacing.xs)),
                )
            }
            Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                Text(
                    row.kind.title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = if (row.status == RowStatus.EMPTY) scheme.onSurfaceVariant else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // A new state cross-fades in; a changed count within the same state just updates.
                AnimatedContent(
                    targetState = row,
                    contentKey = { it.status },
                    transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast()) },
                    label = "rowState",
                ) { shown ->
                    Column {
                        Text(
                            shown.supporting(),
                            style = MaterialTheme.typography.bodyMedium.monoIfDot(),
                            color = scheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (shown.status == RowStatus.CHECKING) Checking(shown.progress)
                    }
                }
            }
            AnimatedVisibility(ready && row.preview.isNotEmpty(), enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = APPEAR_FROM), exit = fadeOut(motion.effectsFast())) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.groupItemGap), modifier = Modifier.clearAndSetSemantics {}) {
                    row.preview.forEach { CleanupThumb(it, CleanupSpec.preview, RoundedCornerShape(Corners.thumb)) }
                }
            }
            if (ready) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = scheme.onSurfaceVariant)
            } else {
                Spacer(Modifier.size(Spacing.xs))
            }
        }
    }
}

/** The small "the phone is working for you" progress (tertiary, design 2.1): wavy, determinate once the count is known. */
@Composable
private fun Checking(progress: Float?) {
    val motion = LocalMotion.current
    val color = MaterialTheme.colorScheme.tertiary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val modifier = Modifier.padding(top = Spacing.xs).widthIn(max = CleanupSpec.checkingWidth).fillMaxWidth()
    // Dot: a row of dots in the Dot colours (the tertiary and tonal track above are Standard's); it moves one dot at a time.
    if (LocalUiStyle.current.isDot) {
        DotProgress(progress?.let { value -> { value } }, modifier)
        return
    }
    when {
        motion.reduced && progress != null -> LinearProgressIndicator(progress = { progress }, modifier = modifier, color = color, trackColor = track)
        motion.reduced -> LinearProgressIndicator(modifier = modifier, color = color, trackColor = track)
        progress != null -> {
            val shown by animateFloatAsState(progress, motion.effects(), label = "checking")
            LinearWavyProgressIndicator(progress = { shown }, modifier = modifier, color = color, trackColor = track)
        }
        else -> LinearWavyProgressIndicator(modifier = modifier, color = color, trackColor = track)
    }
}

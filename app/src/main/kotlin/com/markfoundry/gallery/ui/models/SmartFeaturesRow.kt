package com.markfoundry.gallery.ui.models

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.map.rememberTouchExploration
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.StatusRowSizes
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.delay

private fun RowWords.icon(): ImageVector = when (kind) {
    SmartRowKind.WAITING -> if (wait == SmartWait.START) Icons.Outlined.Schedule else Icons.Outlined.WifiOff
    SmartRowKind.DOWNLOADING -> Icons.Outlined.CloudDownload
    SmartRowKind.PAUSED -> Icons.Outlined.BatteryAlert
    SmartRowKind.READY -> Icons.Outlined.Check
    SmartRowKind.FAILED -> Icons.Outlined.ErrorOutline
}

/**
 * The status row at the top of the Photos grid while the smart features download (design onboarding-v2, 5.2): one slim row
 * inside the grid's scroll, like the partial-access banner, which sits under it. Waiting for Wi-Fi, getting them with a thin
 * progress line and the percent, paused while the battery is low, ready (it stays 4 seconds, then fades), or failed with Try
 * again. Calm colours (the tone of "the phone is working"), never the error colour. The X hides it until the state changes;
 * tapping it opens Settings > Privacy > Downloaded models ([onOpen]). Nothing is drawn, and nothing runs, while there is no
 * download.
 */
@Composable
fun SmartFeaturesRow(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val downloads = rememberModelDownloads()
    val ui = rememberSmartRow { models -> models.forEach(downloads::request) }
    val motion = LocalMotion.current
    val touchExploration = rememberTouchExploration()
    // This composable reads only what changes the words (the state), never the percent: the number and the line read it below,
    // so a download moving does not recompose the row. The last words stay while the row leaves, so they fade out with it.
    val words by remember { derivedStateOf { ui.visible.value?.let { RowWords(it.kind, it.wait) } } }
    var last by remember { mutableStateOf(words) }
    LaunchedEffect(words) { if (words != null) last = words }
    val percent = remember { PercentHolder() }
    // "Ready" holds 4 s then goes; with TalkBack on it waits for the person (Hide), since the fade must not take it away while it is read.
    val ready = words?.kind == SmartRowKind.READY
    LaunchedEffect(ready, touchExploration) {
        if (ready && !touchExploration) {
            delay(SmartRowTracker.READY_HOLD_MS)
            ui.readyShown()
        }
    }
    AnimatedVisibility(
        visible = words != null,
        enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
        // Reduced motion: the ready row disappears without a fade.
        exit = if (motion.reduced) ExitTransition.None else fadeOut(motion.effectsSlow()) + shrinkVertically(motion.spatial()),
        modifier = modifier,
    ) {
        last?.let { row -> RowBody(row, { percent.of(ui.visible.value) }, ui, onOpen) }
    }
}

/** What the row says apart from its number: changes only when the state does. */
private data class RowWords(val kind: SmartRowKind, val wait: SmartWait?)

/** The last percent shown, so a row that is leaving keeps its number instead of falling to 0. */
private class PercentHolder {
    private var last = 0

    fun of(view: SmartRowView?): Int {
        if (view != null) last = view.percent
        return last
    }
}

@Composable
private fun RowBody(words: RowWords, percent: () -> Int, ui: SmartRowUi, onOpen: () -> Unit) {
    val motion = LocalMotion.current
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val container = if (dot) Color.Transparent else scheme.tertiaryContainer
    val content = if (dot) scheme.onSurface else scheme.onTertiaryContainer
    // What TalkBack hears changes every 10 percent, not at every step (the visible number does).
    val spoken by remember(words) { derivedStateOf { SmartRowText.spoken(SmartRowView(words.kind, percent() / TEN * TEN, 0, 0, words.wait)) } }
    val failed = words.kind == SmartRowKind.FAILED
    val label = SmartRowText.label(SmartRowView(words.kind, 0, 0, 0, words.wait))
    Surface(
        color = container,
        contentColor = content,
        shape = if (dot) DotContainerShape else GalleryShape.l,
        modifier = Modifier
            .padding(horizontal = Spacing.screenMargin, vertical = Spacing.s)
            .fillMaxWidth()
            .then(if (dot) Modifier.dotOutline() else Modifier)
            .animateContentSize(motion.spatial())
            // One focus group: click opens Downloaded models; Hide and Try again are actions, so nothing inside is a stop of its own.
            .clearAndSetSemantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
                role = Role.Button
                onClick(label = SmartRowText.OPENS) { onOpen(); true }
                customActions = buildList {
                    add(CustomAccessibilityAction(SmartRowText.HIDE) { ui.close(); true })
                    if (failed) add(CustomAccessibilityAction(SmartRowText.RETRY) { ui.retry(); true })
                }
            },
    ) {
        Column(Modifier.clickable(onClick = onOpen)) {
            Row(
                Modifier.padding(start = Spacing.m).heightIn(min = Spacing.touchTarget),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Crossfade(words, animationSpec = motion.effectsFast(), label = "smartRowIcon") { shown ->
                    Icon(shown.icon(), contentDescription = null, modifier = Modifier.size(StatusRowSizes.icon))
                }
                // The label wraps to a second line at a large font and the row grows.
                Crossfade(label, animationSpec = motion.effectsFast(), label = "smartRowLabel", modifier = Modifier.weight(1f)) { text ->
                    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = Spacing.s))
                }
                when (words.kind) {
                    SmartRowKind.FAILED -> TextButton(
                        onClick = ui::retry,
                        colors = ButtonDefaults.textButtonColors(contentColor = content),
                        modifier = Modifier.heightIn(min = Spacing.touchTarget),
                    ) { Text(dotCase(SmartRowText.RETRY)) }
                    SmartRowKind.DOWNLOADING, SmartRowKind.PAUSED -> Percent(percent)
                    else -> Unit
                }
                IconButton(onClick = ui::close, modifier = Modifier.size(Spacing.touchTarget)) {
                    Icon(Icons.Outlined.Close, contentDescription = SmartRowText.HIDE, modifier = Modifier.size(StatusRowSizes.icon))
                }
            }
            if (words.kind == SmartRowKind.DOWNLOADING || words.kind == SmartRowKind.PAUSED) {
                Progress(percent, Modifier.padding(horizontal = Spacing.m).padding(bottom = Spacing.sm))
            }
        }
    }
}

/** The percent, its digits rolling as it changes (a plain fade with reduced motion). Only this text recomposes as the download moves. */
@Composable
private fun Percent(percent: () -> Int) {
    val motion = LocalMotion.current
    AnimatedContent(
        targetState = percent(),
        transitionSpec = {
            if (motion.reduced) {
                fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast())
            } else {
                val up = targetState > initialState
                (slideInVertically(motion.effects()) { if (up) it else -it } + fadeIn(motion.effects())) togetherWith
                    (slideOutVertically(motion.effects()) { if (up) -it else it } + fadeOut(motion.effectsFast()))
            }
        },
        label = "smartRowPercent",
    ) { value ->
        Text("$value%", style = MaterialTheme.typography.labelLarge)
    }
}

/** The thin line under the words. Moves without easing under reduced motion; Dot draws it as its row of dots. */
@Composable
private fun Progress(percent: () -> Int, modifier: Modifier) {
    val motion = LocalMotion.current
    val target by remember { derivedStateOf { percent() / PERCENT_FULL } }
    val animated by animateFloatAsState(target, motion.effects(), label = "smartRowLine")
    // Read while drawing, so the line moving does not recompose the row.
    LinearProgressIndicator(progress = { if (motion.reduced) target else animated }, modifier = modifier.fillMaxWidth())
}

private const val PERCENT_FULL = 100f
private const val TEN = 10

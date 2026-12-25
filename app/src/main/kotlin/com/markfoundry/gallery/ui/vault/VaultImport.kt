package com.markfoundry.gallery.ui.vault

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.CircularWavyProgressIndicator
import com.markfoundry.gallery.ui.components.dot.PushedTitle
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.tabular
import com.markfoundry.gallery.vault.ExportOutcome
import com.markfoundry.gallery.vault.FileImportResult
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultController.Task

/**
 * Add to Vault (design 5.32, entry): the library in selection mode, titled "Add to Vault", with a filled "Add {n}".
 * Picked items go to the import, which shows its own progress page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VaultPicker(library: List<MediaItem>, settings: AppSettings, onBack: () -> Unit, onPicked: (List<MediaItem>) -> Unit) {
    val motion = LocalMotion.current
    val selection = rememberSelectionState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { if (LocalUiStyle.current.isDot) PushedTitle("Add to Vault") else Text("Add to Vault") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Outlined.Close, contentDescription = "Close") } },
            actions = {
                Button(
                    onClick = { onPicked(selection.selected(library)) },
                    enabled = selection.active,
                    modifier = Modifier.padding(end = Spacing.s),
                ) {
                    AnimatedContent(selection.count, transitionSpec = { motion.rollUp() }, label = "addCount") { n -> Text(dotCase(if (n == 0) "Add" else "Add $n")) }
                }
            },
            scrollBehavior = scroll,
        )
        if (library.isEmpty()) {
            EmptyState(Icons.Outlined.PhotoLibrary, "No photos to add", body = "Photos and videos in your library show here.")
        } else {
            MediaGrid(
                items = library,
                settings = settings,
                onOpen = { i -> selection.toggle(library[i].id) },
                selection = selection,
                contentPadding = PaddingValues(bottom = Spacing.m),
                modifier = Modifier.nestedScroll(scroll.nestedScrollConnection).windowInsetsPadding(WindowInsets.navigationBars),
            )
        }
    }
}

private enum class TaskKind(val title: String, val verb: String) {
    ADD("Add to Vault", "Moving"),
    EXPORT(VaultCopy.EXPORT_TITLE, "Writing"),
    FILE(VaultCopy.IMPORT_FILE, "Adding"),
}

private fun Task.kind(): TaskKind = when (this) {
    is Task.Exporting, is Task.Exported -> TaskKind.EXPORT
    is Task.ReadingFile, is Task.FileImported -> TaskKind.FILE
    else -> TaskKind.ADD
}

/**
 * The progress and result page of a long task (design 5.32 and 5.33): a large wavy ring with the percent, what is
 * happening, and Stop; when it ends, the same page says what happened, with the honest line about Trash. The ring's
 * wave flattens when the task ends. Back stops (adding asks first), or leaves once it is done.
 */
@Composable
internal fun VaultTaskPage(
    controller: VaultController,
    task: Task,
    session: VaultSession,
    onOpenTrash: (() -> Unit)?,
    onDone: () -> Unit,
    onTryAgain: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val kind = task.kind()
    val running = VaultLogic.isRunning(task)
    val ok = VaultLogic.succeeded(task)
    var confirmStop by remember { mutableStateOf(false) }
    // A finished task keeps the ring where it stopped (full when it worked); not state, it only follows [task].
    val last = remember { FloatArray(1) }
    val shown = VaultLogic.fraction(task)?.also { last[0] = it } ?: if (ok) 1f else last[0]

    fun stop() {
        if (kind == TaskKind.ADD) confirmStop = true else controller.stop()
    }
    BackHandler { if (running) stop() else onDone() }
    SideEffect { session.snackbarLift = AboveButton }
    LaunchedEffect(running) {
        if (!running) haptics.perform(if (ok) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
        VaultTopRow(
            nav = ToolbarAction(if (running) "Stop" else "Close", Icons.Outlined.Close, { if (running) stop() else onDone() }),
            motion = motion,
            title = kind.title,
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenMargin),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.heightIn(min = Spacing.l))
            ProgressRing(shown, running, ok, kind)
            Spacer(Modifier.heightIn(min = Spacing.l))
            AnimatedContent(
                running,
                transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast()) },
                label = "taskBody",
            ) { busy ->
                if (busy) Running(task, kind) else Finished(task)
            }
        }
        Column(Modifier.padding(Spacing.screenMargin), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            if (running) {
                OutlinedButton(onClick = ::stop, modifier = Modifier.fillMaxWidth().heightIn(min = VaultSizes.button)) { Text(dotCase("Stop")) }
            } else {
                FinishedButtons(task, controller, onOpenTrash, onDone, onTryAgain)
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(VaultCopy.STOP_ADDING) },
            text = { Text(VaultCopy.STOP_ADDING_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    controller.stop()
                }) { Text("Stop") }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep going") } },
        )
    }
}

@Composable
private fun ProgressRing(fraction: Float, running: Boolean, ok: Boolean, kind: TaskKind) {
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val progress by animateFloatAsState(fraction, motion.effects(), label = "ringProgress")
    val color by animateColorAsState(
        if (running || ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        motion.effects(),
        label = "ringColor",
    )
    val stroke = with(density) { Stroke(width = VaultSizes.ringStroke.toPx(), cap = StrokeCap.Round) }
    val tenth = VaultLogic.tenth(fraction)
    Box(
        Modifier
            .size(VaultSizes.ring)
            // Announced every 10% (design 5.32): the description only changes at each step.
            .clearAndSetSemantics {
                if (running) {
                    contentDescription = VaultCopy.progressSpoken(kind.verb, tenth)
                    liveRegion = LiveRegionMode.Polite
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // The indicator keeps the amplitude it started with, so the finished task's ring is a new, flat one (5.32: the
        // wave drops to 0 when done); reduced motion never waves.
        key(running) {
            CircularWavyProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxSize(),
                color = color,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                stroke = stroke,
                trackStroke = stroke,
                amplitude = if (running && !motion.reduced) WavyProgressIndicatorDefaults.indicatorAmplitude else FLAT,
            )
        }
        AnimatedContent(
            running,
            transitionSpec = { (fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = 0.6f)) togetherWith fadeOut(motion.effectsFast()) },
            label = "ringCentre",
        ) { busy ->
            if (busy) {
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.headlineMedium.tabular.monoIfDot())
            } else {
                Icon(
                    if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(Spacing.xxl),
                )
            }
        }
    }
}

@Composable
private fun Running(task: Task, kind: TaskKind) {
    val motion = LocalMotion.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        when (task) {
            is Task.Importing -> {
                val p = task.progress
                Text(if (p == null) "Getting ready" else VaultCopy.moving(p.total), style = MaterialTheme.typography.headlineSmall)
                if (p != null) {
                    AnimatedContent(VaultCopy.ofTotal(p.processed, p.total), transitionSpec = { motion.rollUp() }, label = "ofTotal") { text ->
                        Text(text, style = MaterialTheme.typography.titleMedium.tabular.monoIfDot())
                    }
                    Text(
                        p.currentName.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                    Column(Modifier.fillMaxWidth().padding(top = Spacing.m)) {
                        CheckRow(VaultCopy.CHECK_COPIED, p.copied, p.total)
                        CheckRow(VaultCopy.CHECK_VERIFIED, p.verified, p.total)
                        CheckRow(VaultCopy.CHECK_TRASHED, p.trashed, p.total)
                    }
                }
            }
            is Task.Exporting -> Bytes(kind, task.bytesDone, task.bytesTotal)
            is Task.ReadingFile -> Bytes(kind, task.bytesDone, task.bytesTotal)
            else -> Unit
        }
        Text(
            VaultCopy.KEEP_OPEN,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.m),
        )
    }
}

@Composable
private fun Bytes(kind: TaskKind, done: Long, total: Long) {
    Text(VaultCopy.percent(kind.verb, if (total <= 0) 0f else done / total.toFloat()), style = MaterialTheme.typography.headlineSmall)
    if (total > 0) {
        Text(
            "${VaultCopy.size(done)} of ${VaultCopy.size(total)}",
            style = MaterialTheme.typography.titleMedium.tabular.monoIfDot(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A checklist row (5.32): the circle fills with a check, on the fast spring, once every item passed that step. */
@Composable
private fun CheckRow(label: String, count: Int, total: Int) {
    val motion = LocalMotion.current
    val done = total > 0 && count >= total
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Spacing.touchTarget)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        AnimatedContent(
            done,
            transitionSpec = { scaleIn(motion.spatialFast(), initialScale = 0.5f) + fadeIn(motion.effectsFast()) togetherWith fadeOut(motion.effectsFast()) },
            label = "check",
        ) { on ->
            if (!on && LocalUiStyle.current.isDot) {
                // Dot: "this could be" is a dotted ring (DESIGN-DOT 3.3), in the icon's 24 dp box.
                Box(Modifier.size(Spacing.icon), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(DotSizes.checkRing).dottedBorder(MaterialTheme.colorScheme.outline, CircleShape))
                }
            } else {
                Icon(
                    if (on) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = if (on) "Done" else null,
                    tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                )
            }
        }
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(count.toString(), style = MaterialTheme.typography.bodyLarge.tabular.monoIfDot())
    }
}

@Composable
private fun Finished(task: Task) {
    val (title, lines) = VaultLogic.summary(task)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        // The summary is announced when the task ends (design 5.32).
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
        for (line in lines) {
            Text(line, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun FinishedButtons(task: Task, controller: VaultController, onOpenTrash: (() -> Unit)?, onDone: () -> Unit, onTryAgain: () -> Unit) {
    val retry = (task as? Task.Exported)?.outcome is ExportOutcome.Failed || (task as? Task.FileImported)?.result == FileImportResult.WrongSecret
    val trash = (task as? Task.Imported)?.result?.moved?.let { it > 0 } == true && onOpenTrash != null
    if (trash && onOpenTrash != null) {
        OutlinedButton(
            onClick = {
                controller.dismissResult()
                onOpenTrash()
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = VaultSizes.button),
        ) { Text(dotCase("Open Trash")) }
    }
    if (retry) {
        VaultButton("Try again", onTryAgain)
        TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(dotCase("Done")) }
    } else {
        VaultButton("Done", onDone)
    }
}

private val FLAT: (Float) -> Float = { 0f }

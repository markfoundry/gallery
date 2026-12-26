package com.markfoundry.gallery.ui.viewer.cutout

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.icon.HoldIconSwitch
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.cutout.Checkerboard
import com.markfoundry.gallery.ml.cutout.PressPoint
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.PRESS_SCALE_KEY
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.FilterChip
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.Slider
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.editor.EditorBackground
import com.markfoundry.gallery.ui.editor.EditorTheme
import com.markfoundry.gallery.ui.models.ModelActions
import com.markfoundry.gallery.ui.models.ModelDownloads
import com.markfoundry.gallery.ui.models.ModelProgress
import com.markfoundry.gallery.ui.models.rememberModelDownloads
import com.markfoundry.gallery.ui.models.rememberModelSizes
import com.markfoundry.gallery.ui.privacy.SecureViewerPage
import com.markfoundry.gallery.ui.privacy.showCopyNote
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.HeaderSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * "Cut out subject": a full-screen tool the viewer opens over itself. It finds the subject of [item] on the phone,
 * shows it on see-through, white, black or a colour, lets the person soften the edge or add a sticker border, and then
 * shares it as a PNG, saves a new PNG copy or copies it. The original is never changed. Like the editor it is always
 * dark, so colour judgement is never skewed by the theme.
 *
 * The model is a download (docs/CUTOUT.md): without it the screen asks for it (the consent sheet first), shows the download,
 * and runs by itself once the file is on the phone ([CutoutModelGate]).
 *
 * [onClose] leaves the tool. [onLibraryChanged] runs after a copy was saved, so the shell reads the library again.
 */
@Composable
internal fun CutoutScreen(
    item: MediaItem,
    settings: AppSettings?,
    onClose: () -> Unit,
    onLibraryChanged: () -> Unit,
    modifier: Modifier = Modifier,
    /** Cut out only the subject at this press (the lift's Edit): null is every subject that is not a speck. */
    pick: PressPoint? = null,
) {
    // blurfix2: Cut out is a screen over the viewer; it shows the photo sharp, so the window is held for a marked folder.
    SecureViewerPage(item, covered = false)
    // The model run, the PNG write and the share all live in this screen's scope, which a launcher icon change removes with the task.
    HoldIconSwitch("cutout")
    EditorTheme(settings) { handBack ->
        val close = { handBack(); onClose() }
        BackHandler(onBack = close)
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val haptics = LocalHaptics.current
        val snackbars = remember { SnackbarHostState() }
        val libraryChanged by rememberUpdatedState(onLibraryChanged)
        val session = remember(item.id) {
            CutoutSession(
                context = context,
                item = item,
                scope = scope,
                say = { text -> scope.launch { snackbars.currentSnackbarData?.dismiss(); snackbars.showSnackbar(text) } },
                libraryChanged = { libraryChanged() },
                finished = { ok -> haptics.perform(if (ok) HapticFeedbackType.Confirm else HapticFeedbackType.Reject) },
                sayCopyNote = { note -> scope.launch { snackbars.showCopyNote(note) } },
                pick = pick,
            )
        }
        // The model file is downloaded on request: follow where it stands (null until the first answer), ask once when it is
        // not here, and start when it is. Closing the screen leaves a download running.
        val downloads = rememberModelDownloads()
        var modelUi by remember { mutableStateOf<ModelUi?>(null) }
        var asked by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { ModelRuntime.get(context).ui(ModelCatalog.CUTOUT).collect { modelUi = it } }
        val step = CutoutModelGate.step(modelUi, session.begun, asked)
        LaunchedEffect(step.ask) {
            if (step.ask) {
                asked = true
                downloads.request(ModelCatalog.CUTOUT)
            }
        }
        // Keyed on the model's state, not on the decision: a run that failed because the file was bad must not start again by itself
        // until the file's state changes (it would loop).
        LaunchedEffect(session, modelUi) { if (step.start) session.start() }
        Surface(
            modifier
                .fillMaxSize()
                // The viewer under this screen must not see any touch.
                .pointerInput(Unit) { detectTapGestures { } },
            color = EditorBackground,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val wide = maxWidth > maxHeight
                    if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            Column(Modifier.weight(1f).fillMaxHeight()) {
                                TopBar(close)
                                Stage(session, snackbars, step.stage, modelUi, downloads, Modifier.weight(1f).fillMaxWidth())
                            }
                            Controls(session, Modifier.widthIn(max = ViewerSizes.sheetMaxWidth / 2).fillMaxHeight())
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            TopBar(close)
                            Stage(session, snackbars, step.stage, modelUi, downloads, Modifier.weight(1f).fillMaxWidth())
                            Controls(session, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Spacing.xxl).padding(horizontal = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        ToolbarIconButton(ToolbarAction(CutoutText.CLOSE, Icons.Outlined.Close, onClose))
        Text(
            dotCase(CutoutText.TITLE),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = Spacing.xs).semantics { heading() },
        )
    }
}

/**
 * The big area: the photo while it works, then the subject on the chosen background, or the reason there is none. The
 * snackbar sits at its foot, above the buttons, so a message never covers what was just tapped. [stage] says what the model
 * allows: a plain loader before the first answer, the model panel (where [modelUi], the download's state, is shown) while the file
 * is not on the phone, else the cut-out itself.
 */
@Composable
private fun Stage(session: CutoutSession, snackbars: SnackbarHostState, stage: CutoutStage, modelUi: ModelUi?, downloads: ModelDownloads, modifier: Modifier = Modifier) {
    Box(modifier) {
        StagePicture(session, stage, modelUi, downloads, Modifier.fillMaxSize())
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).padding(Spacing.m))
    }
}

@Composable
private fun StagePicture(session: CutoutSession, stage: CutoutStage, modelUi: ModelUi?, downloads: ModelDownloads, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val phase = session.phase
    val ready = phase == CutoutPhase.Ready
    val background = session.background

    val solid by animateColorAsState(
        when {
            !ready || background == CutoutBackground.TRANSPARENT -> scheme.surfaceContainerLow
            background == CutoutBackground.WHITE -> Color.White
            background == CutoutBackground.BLACK -> Color.Black
            else -> scheme.primary
        },
        motion.effects(),
        label = "cutoutBackground",
    )
    val checkerAlpha by animateFloatAsState(if (ready && background == CutoutBackground.TRANSPARENT) 1f else 0f, motion.effects(), label = "cutoutChecker")
    val checker = rememberCheckerBrush()

    Box(
        modifier.padding(horizontal = Spacing.m, vertical = Spacing.xs).clip(GalleryShape.l).background(solid).drawBehind {
            if (checkerAlpha > 0f) drawRect(checker, alpha = checkerAlpha)
        },
        contentAlignment = Alignment.Center,
    ) {
        val photo = session.photo
        val cutout = session.cutout
        // The photo fades out as the subject fades in over it, the subject settling from a little smaller.
        val photoAlpha by animateFloatAsState(
            when {
                phase == CutoutPhase.Finding -> DIMMED
                phase == CutoutPhase.NoSubject -> DIMMED
                else -> 0f
            },
            motion.effects(),
            label = "cutoutPhoto",
        )
        val reveal by animateFloatAsState(if (ready) 1f else 0f, motion.spatial(), label = "cutoutReveal")
        if (photo != null) PictureLayer(photo, null, Modifier.graphicsLayer { alpha = photoAlpha })
        if (cutout != null) {
            PictureLayer(
                cutout, CutoutText.PREVIEW,
                Modifier.graphicsLayer {
                    alpha = reveal.coerceIn(0f, 1f)
                    val s = REVEAL_FROM + (1f - REVEAL_FROM) * reveal
                    scaleX = s
                    scaleY = s
                },
            )
        }
        when {
            // Before the first answer about the model: a loader that says nothing (the real "Finding the subject" is announced once the run starts).
            stage == CutoutStage.CHECKING -> CircularProgressIndicator(Modifier.align(Alignment.Center).clearAndSetSemantics { })
            stage == CutoutStage.MODEL_PANEL && modelUi != null ->
                Box(Modifier.background(EditorBackground.copy(alpha = SCRIM)).fillMaxSize()) { ModelNeeded(modelUi, downloads) }
            else -> when (phase) {
                CutoutPhase.Loading, CutoutPhase.Finding -> Working(Modifier.align(Alignment.Center))
                CutoutPhase.NoSubject -> Box(Modifier.background(EditorBackground.copy(alpha = SCRIM)).fillMaxSize()) {
                    EmptyState(Icons.Outlined.ContentCut, CutoutText.NO_SUBJECT, body = CutoutText.NO_SUBJECT_BODY, tone = EmptyTone.NEUTRAL)
                }
                is CutoutPhase.Failed -> Box(Modifier.background(EditorBackground.copy(alpha = SCRIM)).fillMaxSize()) {
                    val retry = CutoutText.canRetry(phase.reason)
                    EmptyState(
                        Icons.Outlined.ContentCut, CutoutText.failureTitle(phase.reason),
                        body = CutoutText.failureBody(phase.reason),
                        actionLabel = if (retry) CutoutText.TRY_AGAIN else null,
                        onAction = if (retry) ({ session.start() }) else null,
                        tone = EmptyTone.ERROR,
                    )
                }
                CutoutPhase.Ready -> Unit
            }
        }
    }
}

/**
 * No model file on the phone yet: what is needed, its size, the download's state and the buttons that fit it (Download, Download
 * now on mobile data, Cancel, Try again: the same ones as Settings). Once the file is here the cut-out starts by itself.
 */
@Composable
private fun ModelNeeded(ui: ModelUi, downloads: ModelDownloads) {
    val model = ModelCatalog.CUTOUT
    val locale = LocalConfiguration.current.locales[0]
    val sizes by rememberModelSizes(model, ui)
    val tone = when (ui) {
        is ModelUi.Failed -> EmptyTone.ERROR
        is ModelUi.Waiting, is ModelUi.Downloading, is ModelUi.Retrying -> EmptyTone.WORKING
        else -> EmptyTone.NEUTRAL
    }
    EmptyState(
        Icons.Outlined.CloudDownload, CutoutText.modelTitle(ui),
        body = CutoutText.modelBody(ui, model, locale),
        tone = tone,
    ) {
        ModelProgress(ui, model, Modifier.widthIn(max = HeaderSizes.emptyBodyMaxWidth))
        ModelActions(model, ui, downloads, sizes.partial, retryAnyFailure = true)
    }
}

@Composable
private fun PictureLayer(bitmap: Bitmap, description: String?, modifier: Modifier) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Image(
        image,
        contentDescription = description,
        contentScale = ContentScale.Fit,
        modifier = modifier.fillMaxSize().padding(Spacing.m),
    )
}

@Composable
private fun Working(modifier: Modifier = Modifier) {
    // On a scrim: the photo behind it can be any colour.
    Surface(modifier, shape = GalleryShape.l, color = EditorBackground.copy(alpha = SCRIM)) {
        Column(
            Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            CircularProgressIndicator()
            Text(CutoutText.FINDING, style = MaterialTheme.typography.titleMedium)
            Text(CutoutText.FINDING_BODY, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

/** The two greys of the squares behind a see-through picture: mid greys, so a dark and a light subject both show. */
@Composable
private fun checkerColors(): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    val base = scheme.surfaceContainerLow
    return scheme.onSurface.copy(alpha = CHECKER_LIGHT).compositeOver(base) to scheme.onSurface.copy(alpha = CHECKER_DARK).compositeOver(base)
}

/** The grey squares behind a see-through picture, as one repeating tile. */
@Composable
private fun rememberCheckerBrush(): Brush {
    val (light, dark) = checkerColors()
    val cell = with(LocalDensity.current) { Spacing.sm.toPx() }.toInt().coerceAtLeast(2)
    return remember(light, dark, cell) {
        val side = 2 * cell
        val pixels = Checkerboard.tile(cell, light.toArgb(), dark.toArgb())
        val bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        ShaderBrush(ImageShader(bitmap.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    }
}

/** Background choices, the sticker border and the soft edge, then the three things to do with the result. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(session: CutoutSession, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val visible = session.phase == CutoutPhase.Ready
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
        exit = fadeOut(motion.effectsFast()) + shrinkVertically(motion.spatialFast()),
        modifier = modifier,
    ) {
        val busy = session.working != null
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Spacing.m, vertical = Spacing.s),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            FlowRow(
                Modifier.fillMaxWidth().semantics { contentDescription = CutoutText.BACKGROUND },
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                for (choice in CutoutBackground.entries) {
                    Swatch(choice, selected = session.background == choice, onSelect = {
                        if (session.background != choice) haptics.perform(HapticFeedbackType.SegmentTick)
                        session.background = choice
                    })
                }
                FilterChip(
                    selected = session.sticker,
                    onClick = {
                        haptics.perform(if (session.sticker) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                        session.sticker = !session.sticker
                    },
                    label = { Text(dotCase(CutoutText.STICKER)) },
                    leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                    modifier = Modifier.padding(start = Spacing.s),
                )
            }
            Text(CutoutText.BACKGROUND_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(CutoutText.SOFTEN, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = Spacing.sm))
                Slider(
                    value = session.softness,
                    onValueChange = { session.softness = it },
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f).semantics { contentDescription = CutoutText.SOFTEN; stateDescription = CutoutText.softness(session.softness) },
                )
                Text(
                    CutoutText.softness(session.softness),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Spacing.sm),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = session::share, enabled = !busy, modifier = Modifier.weight(1f).semantics { contentDescription = CutoutText.SHARE_HINT }) {
                    ButtonLabel(Icons.Outlined.Share, CutoutText.SHARE, working = session.working == CutoutJob.SHARE)
                }
                FilledTonalButton(onClick = session::saveCopy, enabled = !busy, modifier = Modifier.weight(1f).semantics { contentDescription = CutoutText.SAVE_HINT }) {
                    ButtonLabel(Icons.Outlined.Download, CutoutText.SAVE, working = session.working == CutoutJob.SAVE)
                }
                FilledTonalButton(onClick = session::copy, enabled = !busy, modifier = Modifier.semantics { contentDescription = CutoutText.COPY_HINT }) {
                    ButtonLabel(Icons.Outlined.ContentCopy, CutoutText.COPY, working = session.working == CutoutJob.COPY)
                }
            }
        }
    }
}

@Composable
private fun ButtonLabel(icon: ImageVector, label: String, working: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        if (working) {
            CircularProgressIndicator(Modifier.size(Spacing.icon), color = LocalContentColor.current, strokeWidth = HeaderSizes.selectRingStroke)
        } else {
            Icon(icon, contentDescription = null, modifier = Modifier.size(Spacing.icon))
        }
        Text(dotCase(label), maxLines = 1)
    }
}

/** A round background choice: a 48 dp target around a 32 dp disc, ringed when picked. */
@Composable
private fun Swatch(choice: CutoutBackground, selected: Boolean, onSelect: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val interaction = remember { MutableInteractionSource() }
    val ring by animateColorAsState(if (selected) scheme.primary else scheme.outlineVariant, motion.effects(), label = "swatchRing")
    val fill = when (choice) {
        CutoutBackground.TRANSPARENT -> null
        CutoutBackground.WHITE -> Color.White
        CutoutBackground.BLACK -> Color.Black
        CutoutBackground.ACCENT -> scheme.primary
    }
    Box(
        Modifier
            .size(Spacing.xxl)
            .pressScale(interaction, PRESS_SCALE_KEY)
            .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = "${choice.label} background" },
        contentAlignment = Alignment.Center,
    ) {
        val disc = Modifier.size(Spacing.xl).clip(CircleShape)
        val width = if (selected) HeaderSizes.selectRingStroke else 1.dp
        if (fill != null) {
            Box(disc.background(fill).border(width, ring, CircleShape))
        } else {
            val (light, dark) = checkerColors()
            Canvas(disc.border(width, ring, CircleShape)) {
                drawRect(light)
                val half = size.width / 2f
                drawRect(dark, topLeft = Offset(0f, 0f), size = Size(half, half))
                drawRect(dark, topLeft = Offset(half, half), size = Size(half, half))
            }
        }
    }
}

/** The photo's strength while the model works (it is still the thing to look at), and the scrim over it for a message. */
private const val DIMMED = 0.45f
private const val SCRIM = 0.7f

/** How strongly the text colour shows through as the lighter and the darker checker square. */
private const val CHECKER_LIGHT = 0.55f
private const val CHECKER_DARK = 0.38f

/** The cut-out starts this much smaller and settles to full size as it appears. */
private const val REVEAL_FROM = 0.94f

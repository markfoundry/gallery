package com.markfoundry.gallery.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import androidx.compose.material3.Button
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.CircularWavyProgressIndicator
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.actions.ShellActions
import com.markfoundry.gallery.actions.UndoPlan
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.AdjustParam
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.FilterChoice
import com.markfoundry.gallery.edit.Filters
import com.markfoundry.gallery.edit.Geometry
import com.markfoundry.gallery.edit.ReplaceBlock
import com.markfoundry.gallery.edit.ReplaceRules
import com.markfoundry.gallery.edit.ResetScope
import com.markfoundry.gallery.edit.SavedCopy
import com.markfoundry.gallery.icon.HoldIconSwitch
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.privacy.SecureViewerPage
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The photo editor (5.11 to 5.15): non-destructive edits. Save (owner request 12-25) saves a copy or replaces the
 * original, as Settings says ("When saving an edit": ask, the default, with Save as copy picked; or always one of them).
 *
 * Entry point: `EditorScreen(item, onClose, onSaved)`.
 * - [item]: a photo from the library (not a video).
 * - [onClose]: leave without saving. Back with changes asks "Discard changes?" first. Also called after "Replace
 *   original": the editor closes and the shell's snackbar says "Replaced original" with Undo ([ReplaceMessages]).
 * - [onSaved]: a copy was written ([SavedCopy.id] is its MediaStore id); the shell goes back to the viewer and shows
 *   "Saved as a copy" with "View" ([showSavedCopy]). The original is not touched.
 * - [settings]: when passed, the editor's dark scheme is exactly the user's accent or wallpaper colours, and Save follows
 *   its "When saving an edit"; without it the scheme is read from the app's current one and Save asks.
 * - [onSettings]: when passed, the save choice offers "Always do this".
 *
 * The edit history survives rotation (and process death while it is small enough for saved state).
 */
@Composable
fun EditorScreen(
    item: MediaItem,
    onClose: () -> Unit,
    onSaved: (SavedCopy) -> Unit,
    modifier: Modifier = Modifier,
    settings: AppSettings? = null,
    onSettings: (((AppSettings) -> AppSettings) -> Unit)? = null,
) {
    // blurfix2: the editor is a route of its own, so the viewer's hold is gone while it shows (docs/PRIVATE-BLUR.md).
    SecureViewerPage(item, covered = false)
    // The whole route, not only a save: the edit history, a slider or markup stroke in progress, a save or replace running in the
    // session, and "Restore original" all die with the task a launcher icon change removes (docs/ICON.md).
    HoldIconSwitch("editor")
    EditorTheme(settings) { handBack ->
        Surface(modifier.fillMaxSize(), color = EditorBackground, contentColor = MaterialTheme.colorScheme.onSurface) {
            val session: EditorSession = viewModel(key = "editor-${item.id}") { EditorSession(createSavedStateHandle()) }
            EditorContent(
                item, session, settings?.saveEditMode ?: SaveEditMode.ASK, onSettings,
                onClose = { handBack(); onClose() }, onSaved = { handBack(); onSaved(it) },
            )
        }
    }
}

@Composable
private fun EditorContent(
    item: MediaItem,
    session: EditorSession,
    saveMode: SaveEditMode,
    onSettings: (((AppSettings) -> AppSettings) -> Unit)?,
    onClose: () -> Unit,
    onSaved: (SavedCopy) -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHaptics.current
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(item.id) { session.load(context, item) }
    // Writes go through the shell's actions (its system dialog and library refresh outlive this screen); this one is the fallback.
    val local = rememberMediaActions(onChanged = {})
    fun writes() = ShellActions.current?.originals ?: local.originals
    var askSave by rememberSaveable { mutableStateOf(false) }
    var canRestore by remember { mutableStateOf(false) }
    var restorePlan by remember { mutableStateOf(UndoPlan.UNKNOWN) }
    var backupHeld by remember { mutableStateOf(false) }
    LaunchedEffect(item.id, session.saving == null) {
        val w = writes()
        withContext(Dispatchers.IO) {
            canRestore = w.canUndo(item.id)
            backupHeld = w.holdsOriginal(item.id)
        }
        // The photo changed after the backup was made: Restore original cannot put it over the photo, so it says it saves a copy.
        restorePlan = if (canRestore) w.undoPlan(item) else UndoPlan.UNKNOWN
    }

    val ready = session.load as? EditorLoad.Ready
    val stack = session.stack
    val state = session.state
    val saving = session.saving != null
    val enabled = ready != null && !saving
    val edited = stack.state.isEdited

    var tool by rememberSaveable { mutableStateOf(EditorTool.ADJUST) }
    var param by rememberSaveable { mutableStateOf(AdjustParam.EXPOSURE) }
    var holding by remember { mutableStateOf(false) }
    var showOriginal by rememberSaveable { mutableStateOf(false) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(ZoomPan()) }
    val cropMotion = remember { CropMotion() }
    val markup = session.markup
    SideEffect { markup.haptics = haptics }

    // Previews: the edit (every tool but Crop), the upright photo (Crop) and the filter previews (Filters).
    var shown by remember { mutableStateOf<Rendered?>(null) }
    var upright by remember { mutableStateOf<Rendered?>(null) }
    var thumbs by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    val cropping = tool == EditorTool.CROP
    if (ready != null) {
        LaunchedEffect(ready, cropping) {
            if (cropping) {
                snapshotFlow { PreviewRender.uprightState(session.state) }.distinctUntilChanged().collectLatest {
                    upright = PreviewRender.upright(ready.preview, it, PreviewRender.PREVIEW_SIDE)
                }
            } else {
                snapshotFlow { RenderRequest(session.state.without(markup.hidden), session.pending.isDrag()) }.distinctUntilChanged().collectLatest { r ->
                    val out = PreviewRender.output(ready.preview, r.state, if (r.dragging) PreviewRender.DRAG_SIDE else PreviewRender.PREVIEW_SIDE)
                    shown = out
                    markup.rendered(out.state)
                }
            }
        }
        LaunchedEffect(ready, tool == EditorTool.FILTERS) {
            if (tool != EditorTool.FILTERS) return@LaunchedEffect
            snapshotFlow { session.state.copy(filter = FilterChoice(), marks = emptyList()) }.distinctUntilChanged().collectLatest {
                thumbs = PreviewRender.filterThumbs(ready.preview.frame, ready.thumbSource, it)
            }
        }
    }
    // A new shape (crop, rotate) starts unzoomed.
    LaunchedEffect(shown?.state?.geometry) { zoom = ZoomPan() }

    // Notes (5.11): each one once, at the first edit it applies to.
    var note by remember { mutableStateOf<String?>(null) }
    val fresh = if (edited && ready != null) session.notes(context, item).filter { it !in session.notesShown } else emptyList()
    LaunchedEffect(fresh) {
        if (fresh.isEmpty()) return@LaunchedEffect
        note = fresh.joinToString(" ") { it.text }
        session.markNotesShown(fresh)
    }
    LaunchedEffect(note) {
        if (note == null) return@LaunchedEffect
        delay(NOTE_MS)
        note = null
    }

    // The loading line appears only when decoding takes longer than 400 ms (5.46).
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(session.load) {
        slow = false
        if (session.load is EditorLoad.Loading) {
            delay(SLOW_MS)
            slow = true
        }
    }

    LaunchedEffect(session.result) {
        when (val r = session.result) {
            is SaveResult.Saved -> {
                haptics.perform(HapticFeedbackType.Confirm)
                session.consumeResult()
                onSaved(r.copy)
            }
            SaveResult.Failed, SaveResult.TooLarge -> {
                haptics.perform(HapticFeedbackType.Reject)
                session.consumeResult()
                val message = if (r == SaveResult.TooLarge) EditorCopy.SAVE_TOO_LARGE else EditorCopy.SAVE_FAILED
                scope.launch { snackbar.showSnackbar(message) }
            }
            is SaveResult.Replaced -> {
                haptics.perform(HapticFeedbackType.Confirm)
                session.consumeResult()
                val fallback = writes()
                onClose()
                ReplaceMessages.replaced(context.applicationContext, r.item, r.undoable, fallback)
            }
            is SaveResult.Restored -> {
                haptics.perform(HapticFeedbackType.Confirm)
                session.consumeResult()
                onClose()
                ReplaceMessages.say(context.applicationContext, if (r.all) EditorCopy.ORIGINAL_BACK_ALL else EditorCopy.ORIGINAL_BACK)
            }
            SaveResult.Declined, SaveResult.Unfinished, is SaveResult.ReplaceFailed -> {
                haptics.perform(HapticFeedbackType.Reject)
                session.consumeResult()
                val message = when {
                    r == SaveResult.Unfinished -> EditorCopy.CHANGE_UNFINISHED
                    r !is SaveResult.ReplaceFailed -> EditorCopy.REPLACE_DECLINED
                    r.restoring && r.problem == ReplaceProblem.GONE -> EditorCopy.UNDO_GONE
                    else -> EditorCopy.replaceFailed(r.problem)
                }
                scope.launch { snackbar.showSnackbar(message) }
            }
            null -> Unit
        }
    }

    fun leave() {
        markup.settle()
        when (EditorBack.of(session.saving != null, session.stack.state.isEdited)) {
            EditorBack.IGNORE -> Unit
            EditorBack.ASK_DISCARD -> askDiscard = true
            EditorBack.CLOSE -> onClose()
        }
    }
    // Always on: while saving, back is held here so it cannot leave the screen and cancel the save (review P1 #8).
    BackHandler { leave() }

    fun select(next: EditorTool) {
        if (next == tool) return
        if (tool == EditorTool.MARKUP) markup.settle()
        holding = false
        tool = next
    }

    /**
     * Why this photo cannot be replaced (5.11's notes decide it: motion, HDR, see-through), or null. A backup still kept, or a write of
     * the photo that was not finished ([backupHeld], read off the main thread), blocks too: the edit is saved as a copy, so the
     * first original is never at risk.
     */
    fun replaceBlock(): ReplaceBlock? {
        val r = ready ?: return null
        val canLocate = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        return ReplaceRules.block(item.mime, r.preview.features, r.preview.hasAlpha, canLocate, backupKept = backupHeld)
    }

    fun save() {
        markup.settle()
        when (SaveFlow.start(saveMode, replaceBlock() != null)) {
            SaveFlow.COPY -> session.save(context, item)
            SaveFlow.REPLACE -> session.replace(context, item, writes())
            SaveFlow.ASK -> askSave = true
        }
    }

    fun stepFilter(by: Int) {
        val all = Filters.all
        val i = all.indexOfFirst { it.id == state.filter.id }.coerceAtLeast(0)
        val next = all[(i + by).coerceIn(0, all.lastIndex)]
        if (next.id == state.filter.id) return
        val intensity = if (state.filter.id != Filters.NONE) state.filter.intensity else FilterChoice.DEFAULT_INTENSITY
        session.push(EditOp.Filter(next.id, intensity))
    }

    val swipePx = with(density) { Spacing.barHeight.toPx() }
    val compare = CanvasHandler { e, _ ->
        when (e) {
            is CanvasEvent.Down -> holding = enabled
            is CanvasEvent.Move -> if (e.pastSlop) holding = false
            CanvasEvent.Cancel, CanvasEvent.End -> holding = false
            is CanvasEvent.Up -> {
                holding = false
                val t = e.total
                if (tool == EditorTool.FILTERS && enabled && zoom.zoom <= 1.001f && e.pastSlop && abs(t.x) > swipePx && abs(t.x) > SWIPE_RATIO * abs(t.y)) {
                    // Swipe left for the next filter (mirrored right to left).
                    stepFilter(if ((t.x < 0) != rtl) 1 else -1)
                }
            }
            is CanvasEvent.Transform -> Unit
        }
        false
    }
    val markupHandler = CanvasHandler { e, m -> enabled && markup.handle(e, m) }

    val configuration = LocalConfiguration.current
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val side = LocalWidthClass.current == WidthClass.EXPANDED || (landscape && maxHeight < SIDE_LAYOUT_MAX_HEIGHT)
        var tabsHeight by remember { mutableStateOf(0) }

        val topBar: @Composable () -> Unit = {
            TopBar(
                canUndo = stack.canUndo,
                canRedo = stack.canRedo,
                enabled = enabled,
                saving = session.saving,
                canSave = enabled && edited,
                tool = tool,
                toolChanged = toolChanged(tool, stack.state),
                showOriginal = showOriginal,
                onCancel = ::leave,
                onUndo = session::undo,
                onRedo = session::redo,
                onToggleOriginal = { showOriginal = !showOriginal },
                onReset = { session.push(EditOp.Reset(tool.scope)) },
                onSave = ::save,
                onRestore = if (canRestore && enabled) ({ session.restore(item, writes()) }) else null,
                restoreLabel = EditorCopy.restoreLabel(restorePlan),
            )
        }
        val canvas: @Composable (Modifier) -> Unit = { m ->
            when (val load = session.load) {
                EditorLoad.Failed, EditorLoad.TooLarge -> EmptyState(
                    Icons.Outlined.BrokenImage,
                    if (load == EditorLoad.TooLarge) EditorCopy.TOO_LARGE else EditorCopy.OPEN_FAILED,
                    body = if (load == EditorLoad.TooLarge) EditorCopy.TOO_LARGE_BODY else EditorCopy.OPEN_FAILED_BODY,
                    actionLabel = EditorCopy.CLOSE,
                    onAction = onClose,
                    tone = EmptyTone.ERROR,
                    modifier = m,
                )
                else -> Crossfade(cropping && ready != null, m, animationSpec = motion.effects(), label = "canvas") { crop ->
                    val r = load as? EditorLoad.Ready
                    if (crop && r != null) {
                        CropCanvas(upright, state, r.preview.frame, cropMotion, session::push, enabled, Modifier.padding(EditorMetrics.canvasMargin))
                    } else {
                        EditorCanvas(
                            item = item,
                            frame = r?.preview?.frame,
                            shown = shown,
                            original = r?.original,
                            showOriginal = (holding || showOriginal) && r != null,
                            zoom = zoom,
                            onZoom = { zoom = it },
                            handler = if (tool == EditorTool.MARKUP) markupHandler else compare,
                            fadeKey = shown?.state?.filter?.id,
                            actions = { mm, w, h -> if (tool == EditorTool.MARKUP && enabled) markupActions(markup) { mm?.let { Triple(it, w, h) } } else emptyList() },
                            overlay = { mm -> if (tool == EditorTool.MARKUP) drawMarkupOverlay(markup, mm) },
                            modifier = Modifier.padding(EditorMetrics.canvasMargin),
                        )
                    }
                }
            }
        }
        val controls: @Composable (Modifier) -> Unit = { m ->
            AnimatedContent(
                targetState = tool,
                transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) using SizeTransform(clip = false) { _, _ -> motion.spatial() } },
                modifier = m,
                label = "toolControls",
            ) { t ->
                val r = ready
                if (r == null) {
                    Spacer(Modifier.fillMaxWidth().height(EditorMetrics.rulerHeight * 2))
                } else {
                    when (t) {
                        EditorTool.CROP -> CropControls(state, r.preview.frame, cropMotion, { session.pending = it }, session::push, enabled)
                        EditorTool.ADJUST -> AdjustControls(state, r.preview.raster, param, { param = it }, { session.pending = it }, session::push, enabled)
                        EditorTool.FILTERS -> FilterControls(state, thumbs, { session.pending = it }, session::push, enabled)
                        EditorTool.MARKUP -> MarkupControls(markup, enabled)
                    }
                }
            }
        }
        val loadingLine: @Composable () -> Unit = {
            AnimatedVisibility(slow && session.load is EditorLoad.Loading, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(EditorMetrics.colourRing))
            }
        }

        if (side) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    topBar()
                    loadingLine()
                    NoteLine(note)
                    canvas(Modifier.weight(1f).fillMaxWidth())
                }
                Box(Modifier.width(EditorMetrics.sideControls).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    controls(Modifier.fillMaxWidth())
                }
                ToolTabs(tool, ::select, enabled, vertical = true, modifier = Modifier.width(EditorMetrics.sideTools).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                topBar()
                loadingLine()
                NoteLine(note)
                canvas(Modifier.weight(1f).fillMaxWidth())
                controls(Modifier.fillMaxWidth())
                ToolTabs(
                    tool, ::select, enabled, vertical = false,
                    modifier = Modifier.padding(top = Spacing.s, bottom = Spacing.s).onSizeChanged { tabsHeight = it.height },
                )
            }
        }
        // 12 dp above the tool tabs (6.6).
        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = with(density) { tabsHeight.toDp() } + Spacing.sm)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }

    if (askSave) {
        SaveChoiceSheet(
            block = replaceBlock(),
            canRemember = SaveFlow.canRemember(onSettings != null, replaceBlock()),
            onDismiss = { askSave = false },
            onSave = { choice, always ->
                askSave = false
                if (always) onSettings?.invoke { it.copy(saveEditMode = if (choice == SaveChoice.REPLACE) SaveEditMode.REPLACE else SaveEditMode.COPY) }
                if (choice == SaveChoice.REPLACE) session.replace(context, item, writes()) else session.save(context, item)
            },
        )
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text(EditorCopy.DISCARD_TITLE) },
            text = { Text(EditorCopy.DISCARD_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    askDiscard = false
                    onClose()
                }) { Text(EditorCopy.DISCARD) }
            },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text(EditorCopy.KEEP_EDITING) } },
        )
    }
}

/**
 * Cancel at the start, Undo and Redo in the middle once there is history, the overflow (Show original, Reset {tool},
 * and Restore original while a replace of this photo can be undone) and Save at the end. While saving, the button
 * shows a wavy progress ring and "Saving..." (a flat ring with reduced motion, 7.10).
 */
@Composable
private fun TopBar(
    canUndo: Boolean,
    canRedo: Boolean,
    enabled: Boolean,
    saving: Float?,
    canSave: Boolean,
    tool: EditorTool,
    toolChanged: Boolean,
    showOriginal: Boolean,
    onCancel: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToggleOriginal: () -> Unit,
    onReset: () -> Unit,
    onSave: () -> Unit,
    onRestore: (() -> Unit)? = null,
    restoreLabel: String = EditorCopy.RESTORE_ORIGINAL,
) {
    val motion = LocalMotion.current
    Box(Modifier.fillMaxWidth().height(EditorMetrics.topBarHeight).padding(horizontal = Spacing.s)) {
        TextButton(onClick = onCancel, enabled = saving == null, modifier = Modifier.align(Alignment.CenterStart)) { Text(EditorCopy.CANCEL) }
        AnimatedVisibility(
            visible = canUndo || canRedo,
            enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = APPEAR_SCALE),
            exit = fadeOut(motion.effects()) + scaleOut(motion.spatialFast(), targetScale = APPEAR_SCALE),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Row {
                ToolbarIconButton(ToolbarAction(EditorCopy.UNDO, Icons.AutoMirrored.Outlined.Undo, onUndo, enabled = canUndo && enabled))
                ToolbarIconButton(ToolbarAction(EditorCopy.REDO, Icons.AutoMirrored.Outlined.Redo, onRedo, enabled = canRedo && enabled))
            }
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            var menu by remember { mutableStateOf(false) }
            Box {
                ToolbarIconButton(ToolbarAction(EditorCopy.MORE, Icons.Outlined.MoreVert, { menu = true }, enabled = enabled))
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(EditorCopy.SHOW_ORIGINAL) },
                        leadingIcon = { Icon(Icons.Outlined.Compare, contentDescription = null) },
                        trailingIcon = { if (showOriginal) Icon(Icons.Outlined.Check, contentDescription = null) },
                        onClick = {
                            menu = false
                            onToggleOriginal()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(tool.resetLabel) },
                        leadingIcon = { Icon(Icons.Outlined.RestartAlt, contentDescription = null) },
                        enabled = toolChanged,
                        onClick = {
                            menu = false
                            onReset()
                        },
                    )
                    if (onRestore != null) {
                        DropdownMenuItem(
                            text = { Text(restoreLabel) },
                            leadingIcon = { Icon(Icons.Outlined.SettingsBackupRestore, contentDescription = null) },
                            onClick = {
                                menu = false
                                onRestore()
                            },
                        )
                    }
                }
            }
            Button(onClick = onSave, enabled = canSave, modifier = Modifier.height(Spacing.xl + Spacing.s)) {
                AnimatedContent(
                    targetState = saving != null,
                    transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) using SizeTransform(clip = false) { _, _ -> motion.spatialFast() } },
                    label = "saveButton",
                ) { busy ->
                    if (busy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            val p = { saving ?: 0f }
                            val ring = Modifier.size(EditorMetrics.saveProgress)
                            if (motion.reduced) {
                                CircularProgressIndicator(progress = p, modifier = ring, strokeWidth = EditorMetrics.colourRing)
                            } else {
                                CircularWavyProgressIndicator(progress = p, modifier = ring)
                            }
                            Text(EditorCopy.SAVING)
                        }
                    } else {
                        Text(EditorCopy.SAVE)
                    }
                }
            }
        }
    }
}

/** What the preview renders: the edit, and whether a finger is moving it (then a lighter proxy keeps up). */
private data class RenderRequest(val state: EditState, val dragging: Boolean)

/** Sliders and the straighten ruler move a pending op on every frame; the eraser's pick is not a drag. */
private fun EditOp?.isDrag(): Boolean = this is EditOp.Adjust || this is EditOp.Filter || this is EditOp.Straighten

private fun EditState.without(ids: Set<Int>): EditState = if (ids.isEmpty()) this else copy(marks = marks.filter { it.id !in ids })

private val EditorTool.scope: ResetScope
    get() = when (this) {
        EditorTool.CROP -> ResetScope.GEOMETRY
        EditorTool.ADJUST -> ResetScope.ADJUST
        EditorTool.FILTERS -> ResetScope.FILTER
        EditorTool.MARKUP -> ResetScope.MARKUP
    }

/** Whether "Reset {tool}" has anything to reset. */
internal fun toolChanged(tool: EditorTool, s: EditState): Boolean = when (tool) {
    EditorTool.CROP -> s.geometry != Geometry()
    EditorTool.ADJUST -> !s.adjust.isZero || s.autoOn
    EditorTool.FILTERS -> s.filter != FilterChoice()
    EditorTool.MARKUP -> s.marks.isNotEmpty()
}

private const val NOTE_MS = 6_000L
private const val SLOW_MS = 400L
private const val SWIPE_RATIO = 1.5f
private const val APPEAR_SCALE = 0.8f
private val SIDE_LAYOUT_MAX_HEIGHT = Spacing.xxl * 10

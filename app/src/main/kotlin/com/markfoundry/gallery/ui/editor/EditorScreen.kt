package com.markfoundry.gallery.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.AdjustParam
import com.markfoundry.gallery.edit.Aspect
import com.markfoundry.gallery.edit.AutoAdjust
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditPreview
import com.markfoundry.gallery.edit.EditSource
import com.markfoundry.gallery.edit.EditStack
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.FilterChoice
import com.markfoundry.gallery.edit.Filters
import com.markfoundry.gallery.edit.GeometryMath
import com.markfoundry.gallery.edit.Renderer
import com.markfoundry.gallery.edit.ResetScope
import com.markfoundry.gallery.edit.SaveFailedException
import com.markfoundry.gallery.edit.SaveRules
import com.markfoundry.gallery.edit.SavedCopy
import com.markfoundry.gallery.edit.Saver as CopySaver
import com.markfoundry.gallery.edit.toBitmap
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tool(val label: String) { CROP("Crop"), ADJUST("Adjust"), FILTERS("Filters"), MARKUP("Markup") }

/** Long side of the on-screen proxy the editor works on; the saved copy uses the original. */
private const val PREVIEW_SIDE = 1440

private val StackSaver = Saver<EditStack, String>(save = { it.toJson() }, restore = { EditStack.fromJson(it) })

/**
 * The photo editor (5.11 to 5.15), plain controls for now; the designed tools follow the foundation.
 *
 * Entry point: `EditorScreen(item, onClose, onSaved)`.
 * - [item]: a photo from the library (not a video).
 * - [onClose]: leave without saving. Back with changes asks "Discard changes?" first.
 * - [onSaved]: the copy was written ([SavedCopy.id] is its MediaStore id); the caller usually reopens
 *   the viewer on it and shows "Saved as a copy". The original file is never written.
 *
 * The edit history survives rotation and process death (saved as the stack's JSON).
 */
@Composable
fun EditorScreen(item: MediaItem, onClose: () -> Unit, onSaved: (SavedCopy) -> Unit, modifier: Modifier = Modifier) {
    val outer = MaterialTheme.colorScheme
    // Always dark, so colour judgement is not skewed by a light frame.
    val scheme = if (outer.background.luminance() < 0.5f) outer else darkColorScheme()
    MaterialTheme(colorScheme = scheme) {
        Surface(modifier.fillMaxSize(), color = Color.Black, contentColor = scheme.onSurface) {
            EditorContent(item, onClose, onSaved)
        }
    }
}

@Composable
private fun EditorContent(item: MediaItem, onClose: () -> Unit, onSaved: (SavedCopy) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var stack by rememberSaveable(item.id, stateSaver = StackSaver) { mutableStateOf(EditStack()) }
    var pending by remember { mutableStateOf<EditOp?>(null) }
    var tool by rememberSaveable { mutableStateOf(Tool.ADJUST) }
    var showOriginal by remember { mutableStateOf(false) }
    var askDiscard by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<Float?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var preview by remember(item.id) { mutableStateOf<EditPreview?>(null) }
    var rendered by remember { mutableStateOf<ImageBitmap?>(null) }
    var original by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(item.id) {
        val p = withContext(Dispatchers.IO) { runCatching { EditSource.loadPreview(context.contentResolver, item.uri, item.mime, PREVIEW_SIDE) }.getOrNull() }
        if (p == null) loadFailed = true
        preview = p
    }
    LaunchedEffect(preview) {
        val p = preview ?: return@LaunchedEffect
        original = withContext(Dispatchers.Default) { render(p, EditState()) }
        snapshotFlow { stack.preview(pending) }.collectLatest { state ->
            rendered = withContext(Dispatchers.Default) { render(p, state) }
        }
    }

    fun push(op: EditOp) {
        pending = null
        stack = stack.push(op)
    }

    val state = stack.preview(pending)
    BackHandler(enabled = saving == null) { if (stack.state.isEdited) askDiscard = true else onClose() }

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { if (stack.state.isEdited) askDiscard = true else onClose() }, enabled = saving == null) { Text("Cancel") }
                Spacer(Modifier.weight(1f))
                if (stack.canUndo || stack.canRedo) {
                    IconButton(onClick = { stack = stack.undo() }, enabled = stack.canUndo && saving == null) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                    }
                    IconButton(onClick = { stack = stack.redo() }, enabled = stack.canRedo && saving == null) {
                        Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    enabled = saving == null && preview != null && stack.state.isEdited,
                    onClick = {
                        saving = 0f
                        scope.launch {
                            try {
                                val copy = CopySaver.saveCopy(context, item, stack.state, onProgress = { saving = it })
                                onSaved(copy)
                            } catch (e: SaveFailedException) {
                                android.util.Log.w("EditorScreen", "EditorScreen: save failed for ${item.id}", e)
                                snackbar.showSnackbar("Could not save. Free up some space and try again.")
                            } finally {
                                saving = null
                            }
                        }
                    },
                ) {
                    if (saving != null) {
                        CircularProgressIndicator(progress = { saving ?: 0f }, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Saving...")
                    } else {
                        Text("Save copy")
                    }
                }
            }

            Box(
                Modifier.weight(1f).fillMaxWidth().padding(16.dp)
                    .pointerInput(Unit) {
                        detectTapGestures(onPress = {
                            showOriginal = true
                            tryAwaitRelease()
                            showOriginal = false
                        })
                    },
                contentAlignment = Alignment.Center,
            ) {
                val shown = if (showOriginal) original else rendered
                when {
                    loadFailed -> Text("Could not open this photo.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    shown == null -> CircularProgressIndicator()
                    else -> Image(shown, contentDescription = if (showOriginal) "Original" else "Edited photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                if (showOriginal) {
                    Text("Original", Modifier.align(Alignment.TopCenter), color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
            }

            val p = preview
            if (p != null) {
                val canLocate = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
                val notes = SaveRules.notes(item.mime, p.features, stack.state, p.hasAlpha, canLocate)
                if (notes.isNotEmpty() && stack.state.isEdited) {
                    Text(
                        notes.joinToString(" ") { it.text },
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    when (tool) {
                        Tool.CROP -> CropControls(p, state, onPending = { pending = it }, onPush = ::push)
                        Tool.ADJUST -> AdjustControls(p, state, onPending = { pending = it }, onPush = ::push)
                        Tool.FILTERS -> FilterControls(state, onPending = { pending = it }, onPush = ::push)
                        Tool.MARKUP -> Text("Markup comes later.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(16.dp)) {
                Tool.entries.forEachIndexed { i, t ->
                    SegmentedButton(
                        selected = tool == t,
                        onClick = { tool = t },
                        shape = SegmentedButtonDefaults.itemShape(i, Tool.entries.size),
                        enabled = saving == null,
                    ) { Text(t.label) }
                }
            }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("Discard changes?") },
            confirmButton = { TextButton(onClick = { askDiscard = false; onClose() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Keep editing") } },
        )
    }
}

private fun render(p: EditPreview, state: EditState): ImageBitmap =
    Renderer.render(p.raster, Renderer.planPreview(state, p.frame, p.raster, PREVIEW_SIDE)).toBitmap().asImageBitmap()

@Composable
private fun CropControls(p: EditPreview, state: EditState, onPending: (EditOp) -> Unit, onPush: (EditOp) -> Unit) {
    val g = state.geometry
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in Aspect.entries) {
            FilterChip(
                selected = g.aspect == a,
                onClick = {
                    val (uw, uh) = GeometryMath.uprightSize(p.frame, g)
                    onPush(EditOp.Crop(GeometryMath.aspectCrop(a, uw, uh, g.crop), a))
                },
                label = { Text(a.label) },
            )
        }
    }
    val deg = g.straighten
    Text(
        if (deg == 0f) "0 deg" else "%+.1f deg".format(deg),
        Modifier.fillMaxWidth().padding(top = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = if (deg == 0f) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
    )
    EditSlider(
        value = deg,
        range = -45f..45f,
        label = "Straighten",
        valueText = "%.1f degrees".format(deg),
        toOp = { v -> EditOp.Straighten((v * 2).roundToInt() / 2f) },
        onPending = onPending,
        onPush = onPush,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onPush(EditOp.Rotate(-1)) }) { Icon(Icons.AutoMirrored.Rounded.RotateLeft, contentDescription = "Rotate left") }
        IconButton(onClick = { onPush(EditOp.Flip) }) { Icon(Icons.Rounded.Flip, contentDescription = "Flip horizontally") }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { onPush(EditOp.Reset(ResetScope.GEOMETRY)) }, enabled = !g.isIdentity) { Text("Reset") }
    }
}

@Composable
private fun AdjustControls(p: EditPreview, state: EditState, onPending: (EditOp) -> Unit, onPush: (EditOp) -> Unit) {
    var param by rememberSaveable { mutableStateOf(AdjustParam.EXPOSURE) }
    val value = state.adjust[param]
    Text(
        "${param.label} ${if (value > 0) "+$value" else "$value"}",
        Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.labelLarge,
        color = if (value == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
    )
    EditSlider(
        value = value.toFloat(),
        range = param.min.toFloat()..param.max.toFloat(),
        label = param.label,
        valueText = "${param.label}, $value",
        toOp = { v -> EditOp.Adjust(param, v.roundToInt()) },
        onPending = onPending,
        onPush = onPush,
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = state.autoOn,
            onClick = {
                onPush(if (state.autoOn) EditOp.Auto(false) else EditOp.Auto(true, AutoAdjust.compute(AutoAdjust.histogram(p.raster))))
            },
            label = { Text("Auto") },
        )
        for (a in AdjustParam.entries) {
            FilterChip(
                selected = param == a,
                onClick = { param = a },
                label = { Text(if (state.adjust[a] != 0) "${a.label} *" else a.label) },
            )
        }
        TextButton(onClick = { onPush(EditOp.Reset(ResetScope.ADJUST)) }, enabled = !state.adjust.isZero) { Text("Reset adjustments") }
    }
}

@Composable
private fun FilterControls(state: EditState, onPending: (EditOp) -> Unit, onPush: (EditOp) -> Unit) {
    val f = state.filter
    if (f.id != Filters.NONE) {
        Text("${Filters.byId(f.id).name} ${f.intensity}", Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge)
        EditSlider(
            value = f.intensity.toFloat(),
            range = 0f..100f,
            label = "Intensity",
            valueText = "${f.intensity} percent",
            toOp = { v -> EditOp.Filter(f.id, v.roundToInt()) },
            onPending = onPending,
            onPush = onPush,
            key = f.id,
        )
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (spec in Filters.all) {
            FilterChip(
                selected = f.id == spec.id,
                // Tapping the selected filter again jumps the intensity back to the default.
                onClick = { onPush(EditOp.Filter(spec.id, if (f.id == spec.id) FilterChoice.DEFAULT_INTENSITY else f.intensity.takeIf { f.id != Filters.NONE } ?: FilterChoice.DEFAULT_INTENSITY)) },
                label = { Text(spec.name) },
            )
        }
    }
}

/**
 * A slider that shows its op as pending while dragging and records it once on release, so undo steps
 * through gestures. [key] resets it when it starts controlling something else.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    label: String,
    valueText: String,
    toOp: (Float) -> EditOp,
    onPending: (EditOp) -> Unit,
    onPush: (EditOp) -> Unit,
    key: Any = label,
) {
    val state = remember(key, range) { SliderState(value, 0, range) }
    var last by remember(key) { mutableStateOf<EditOp?>(null) }
    // Follow undo, redo and resets, but never fight the finger.
    LaunchedEffect(value) { if (!state.isDragging && state.value != value) state.value = value }
    Slider(
        state = state,
        onValueChange = { v ->
            state.value = v
            toOp(v).also { last = it; onPending(it) }
        },
        onValueChangeFinished = {
            last?.let(onPush)
            last = null
        },
        modifier = Modifier.semantics { contentDescription = label; stateDescription = valueText },
    )
}

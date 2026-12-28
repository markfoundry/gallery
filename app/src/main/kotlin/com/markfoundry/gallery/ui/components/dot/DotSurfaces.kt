package com.markfoundry.gallery.ui.components.dot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheetDefaults
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.markfoundry.gallery.ui.components.segmentPath
import com.markfoundry.gallery.ui.theme.DotCorners
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import androidx.compose.material3.AlertDialog as M3AlertDialog
import androidx.compose.material3.DropdownMenu as M3DropdownMenu
import androidx.compose.material3.ModalBottomSheet as M3ModalBottomSheet
import androidx.compose.material3.SnackbarHost as M3SnackbarHost

/*
 * Drop-in Dot forms of Material's containers (DESIGN-DOT 5, "Sheets, dialogs, menus, snackbar"). Screens import these
 * instead of `androidx.compose.material3.*` (DotKitGuardTest keeps it that way): the same names, parameters and
 * Material defaults. In the Standard style they call Material with exactly what they were given, so every other Look
 * is unchanged. Under Dot the container is the plain surface with a 1 dp `outlineVariant` outline, with no tonal fill,
 * tonal elevation or shadow (a caller's container colour is a Standard choice and is not used); sheets get the
 * three-dot handle and a 60% scrim on black; the snackbar is an inverted capsule.
 */

/** Material's AlertDialog; under Dot on the surface with a 1 dp outline. */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties(),
) {
    val dot = LocalUiStyle.current.isDot
    M3AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = if (dot) modifier.dotOutline(shape) else modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = shape,
        containerColor = if (dot) MaterialTheme.colorScheme.surface else containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = if (dot) 0.dp else tonalElevation,
        properties = properties,
    )
}

/** Material's default drag handle, kept as one value so the Dot sheet can tell "not given" from a caller's own. */
@OptIn(ExperimentalMaterial3Api::class)
private val DefaultDragHandle: @Composable () -> Unit = { BottomSheetDefaults.DragHandle() }

/**
 * Material's ModalBottomSheet. Under Dot: `surfaceContainerLow` (the spec's sheet role), a 1 dp outline along the top
 * and sides drawn by [DotSheetHandle], the three-dot handle (a caller's own handle was a Standard edge treatment; null
 * still means none) and a 60% scrim on black, where 32% does not show.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: (@Composable () -> Unit)? = DefaultDragHandle,
    // The sheet's own window: a sheet that shows what the secure window hides sets its secure policy here (it is a window of its own).
    properties: ModalBottomSheetProperties = ModalBottomSheetDefaults.properties,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!LocalUiStyle.current.isDot) {
        M3ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            sheetMaxWidth = sheetMaxWidth,
            shape = shape,
            containerColor = containerColor,
            contentColor = contentColor,
            scrimColor = scrimColor,
            dragHandle = dragHandle,
            properties = properties,
            content = content,
        )
        return
    }
    val scheme = MaterialTheme.colorScheme
    val outlined = dragHandle != null
    M3ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        sheetMaxWidth = sheetMaxWidth,
        shape = shape,
        containerColor = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
        scrimColor = dotScrim(),
        dragHandle = if (outlined) ({ DotSheetHandle() }) else null,
        properties = properties,
    ) {
        if (!outlined) Box(Modifier.fillMaxWidth().sheetEdge(scheme.outlineVariant))
        content()
    }
}

/** The scrim behind Dot sheets and pickers: 60% on black (32% is lost there), Material's 32% on white. */
@Composable
internal fun dotScrim(): Color = MaterialTheme.colorScheme.scrim.copy(alpha = if (LocalThemeFlags.current.dark) DOT_SCRIM_DARK else DOT_SCRIM_LIGHT)

private const val DOT_SCRIM_DARK = 0.6f
private const val DOT_SCRIM_LIGHT = 0.32f

/**
 * The Dot sheet handle (DESIGN-DOT 5): three dots on a full-width strip at the sheet's top, which also draws the
 * sheet's outline (its rounded top and its sides, run far down and clipped by the sheet), so the line moves with the
 * sheet as it is dragged. Material wraps it with the expand, collapse and dismiss actions; TalkBack hears "Drag handle".
 * [edge] false draws the dots only, for a sheet that has its own border (the viewer's info sheet).
 */
@Composable
fun DotSheetHandle(modifier: Modifier = Modifier, edge: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.outline
    Box(
        modifier
            .fillMaxWidth()
            .height(DotSizes.handleStrip)
            .then(if (edge) Modifier.sheetEdge(scheme.outlineVariant) else Modifier)
            .semantics { contentDescription = "Drag handle" }
            .drawBehind {
                val d = DotSizes.handleDot.toPx()
                val step = d + DotSizes.handleGap.toPx()
                for (i in -1..1) drawCircle(ink, d / 2, Offset(size.width / 2 + i * step, size.height / 2))
            },
    )
}

/** The sheet's outline from this node's top: 28 dp corners, then the sides run on below it (the sheet clips them). */
private fun Modifier.sheetEdge(color: Color): Modifier = drawBehind {
    val stroke = DotSizes.outline.toPx()
    val half = stroke / 2
    val r = DotCorners.large.toPx()
    val path = segmentPath(size.width, half, half + SHEET_SIDES_PX, half, r, first = true, last = false)
    drawPath(path, color, style = Stroke(stroke))
}

/** How far the sheet's side lines run down: past any sheet; the sheet's own clip ends them. */
private const val SHEET_SIDES_PX = 100_000f

/** Material's DropdownMenu; under Dot on the surface with a 1 dp outline, no elevation and no shadow. */
@Composable
fun DropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    shape: Shape = MenuDefaults.shape,
    containerColor: Color = MenuDefaults.containerColor,
    tonalElevation: Dp = MenuDefaults.TonalElevation,
    shadowElevation: Dp = MenuDefaults.ShadowElevation,
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dot = LocalUiStyle.current.isDot
    val scheme = MaterialTheme.colorScheme
    M3DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        shape = shape,
        containerColor = if (dot) scheme.surface else containerColor,
        tonalElevation = if (dot) 0.dp else tonalElevation,
        shadowElevation = if (dot) 0.dp else shadowElevation,
        border = if (dot) BorderStroke(DotSizes.outline, scheme.outlineVariant) else border,
        content = content,
    )
}

/** Material's default snackbar, kept as one value so Dot can tell "not given" from a caller's own. */
private val DefaultSnackbar: @Composable (SnackbarData) -> Unit = { Snackbar(it) }

/** Material's SnackbarHost; under Dot its default snackbar is the inverted capsule (DESIGN-DOT 5). */
@Composable
fun SnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier, snackbar: @Composable (SnackbarData) -> Unit = DefaultSnackbar) {
    val shown = if (snackbar === DefaultSnackbar && LocalUiStyle.current.isDot) DotSnackbar else snackbar
    M3SnackbarHost(hostState, modifier, shown)
}

private val DotSnackbar: @Composable (SnackbarData) -> Unit = { Snackbar(it, shape = CircleShape) }

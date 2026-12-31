package com.markfoundry.gallery.ui.viewer

import android.Manifest
import android.os.Build
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.Exif
import com.markfoundry.gallery.data.MediaDetails
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.AssistChip
import com.markfoundry.gallery.ui.components.dot.DotSheetHandle
import com.markfoundry.gallery.ui.components.dot.DotText
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.formatDuration
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.dates.DateEditText
import com.markfoundry.gallery.ui.people.PeopleInPhotoRow
import com.markfoundry.gallery.ui.tags.TagsInfoRow
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The info sheet's position (design 5.10 and 7.6): a non-modal sheet inside the viewer with closed, half and full
 * detents. [visible] is its visible height in px; the photo's pose is a pure function of it. Drags (on the sheet or
 * on the photo) move it directly; on release it settles to a detent with the spatial spring.
 */
@Stable
internal class InfoSheetState {
    val visible = Animatable(0f)
    var anchors by mutableStateOf(SheetMath.Anchors(0f, 0f))
        internal set
    /** Where the sheet is going. Not CLOSED from the moment it is asked to open, so its content composes and measures. */
    var detent by mutableStateOf(SheetMath.Detent.CLOSED)
        private set
    var dragging by mutableStateOf(false)
        private set
    internal var releaseVelocity = 0f
        private set

    val isOpen: Boolean get() = detent != SheetMath.Detent.CLOSED || visible.value > 0.5f

    fun open(at: SheetMath.Detent = SheetMath.Detent.HALF) {
        releaseVelocity = 0f
        detent = at
    }

    fun close() {
        releaseVelocity = 0f
        detent = SheetMath.Detent.CLOSED
    }

    /** [deltaUp] > 0 grows the sheet. The first drag of a closed sheet opens it (so it composes). */
    suspend fun dragBy(deltaUp: Float) {
        dragging = true
        if (detent == SheetMath.Detent.CLOSED && deltaUp > 0f) detent = SheetMath.Detent.HALF
        val cap = if (anchors.full > 0f) anchors.full else Float.MAX_VALUE
        visible.snapTo((visible.value + deltaUp).coerceIn(0f, cap))
    }

    fun release(velocityUp: Float) {
        releaseVelocity = velocityUp
        detent = SheetMath.settle(visible.value, velocityUp, anchors)
        dragging = false
    }
}

/**
 * The details sheet (design 5.10): when, what file, which camera, where, which folder. Not modal: the pager stays live
 * behind it and every row follows the page. Tap or long press a value to copy it (a row with its own tap, the folder, opens it).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InfoSheet(
    state: InfoSheetState,
    item: MediaItem,
    viewerHeightPx: Float,
    topChromePx: Float,
    onSetAs: () -> Unit,
    onPrint: (() -> Unit)?,
    onCopyTo: () -> Unit,
    onShowInFolder: (() -> Unit)?,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenPerson: ((Long) -> Unit)? = null, // U07: a face chip opens that person's page
    onOpenTag: ((Long) -> Unit)? = null, // U08: a tag chip opens that tag's photos
    onTagRemoved: ((message: String, undo: suspend () -> Unit) -> Unit)? = null, // U08: the x on a tag chip offers Undo
    onMoveToVault: (() -> Unit)? = null, // vault3
    onAddToAlbum: (() -> Unit)? = null, // albums3
    onEditDate: (() -> Unit)? = null, // dates4: "Edit" beside the time opens "Change date and time"
    onRemoveLocation: (() -> Unit)? = null, // "Remove" on the location row (owner request 12-25)
    onShowOnMap: ((lat: Double, lon: Double) -> Unit)? = null, // a tap on the location row opens the Map on that place (owner request 29 Dec)
    backupLine: String? = null, // "Backed up to your cloud on ..." or "Not backed up yet" (docs/CLOUD_GRID.md, "Backup marks"); null: no line
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val clipboard = LocalClipboard.current
    val haptics = LocalHaptics.current
    val locale = LocalConfiguration.current.locales[0]
    val is24h = DateFormat.is24HourFormat(context)
    val zone = ZoneId.systemDefault()
    var reload by remember { mutableIntStateOf(0) }
    val details by produceState<MediaDetails?>(null, item.id, item.modifiedSec, reload) {
        value = null
        value = withContext(Dispatchers.IO) { Exif.read(context, item) }
    }
    // Rows that wait for the file to be read fade in when it is (the sheet's height follows on its spring).
    val detailAlpha = animateFloatAsState(if (details != null) 1f else 0f, motion.effects(), label = "detailsIn")
    val fadeIn = Modifier.graphicsLayer { alpha = detailAlpha.value }
    val allowLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) reload++ }
    val maxHeight = (viewerHeightPx - topChromePx).coerceAtLeast(0f)

    LaunchedEffect(state.detent, state.anchors, state.dragging) {
        if (!state.dragging) state.visible.animateTo(state.anchors.of(state.detent), motion.spatial(), state.releaseVelocity)
    }

    fun copy(label: String, value: String) {
        haptics.perform(HapticFeedbackType.Confirm)
        scope.launch {
            clipboard.setClipEntry(ClipEntry(detailsClip(label, value)))
            if (copyNeedsOwnMessage(Build.VERSION.SDK_INT)) onMessage("Copied")
        }
    }

    val nested = remember(state) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Finger up while the sheet can still grow: grow it before the content scrolls.
                if (available.y < 0f && state.visible.value < state.anchors.full - 0.5f) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { state.dragBy(-available.y) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // Content at its top and the finger still going down: the sheet follows.
                if (available.y > 0f && source == NestedScrollSource.UserInput) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { state.dragBy(-available.y) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!state.dragging) return Velocity.Zero
                state.release(-available.y)
                return available
            }
        }
    }
    val drag = rememberDraggableState { delta -> scope.launch(start = CoroutineStart.UNDISPATCHED) { state.dragBy(-delta) } }
    val amoled = LocalThemeFlags.current.amoled

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
        border = if (amoled) androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = with(density) { maxHeight.toDp() })
            .onSizeChanged { state.anchors = SheetMath.anchors(viewerHeightPx, it.height.toFloat(), maxHeight) }
            .offset { IntOffset(0, ((state.anchors.full - state.visible.value).coerceAtLeast(0f)).roundToInt()) }
            .draggable(
                drag,
                Orientation.Vertical,
                onDragStopped = { v -> state.release(-v) },
            )
            .semantics { paneTitle = "Details" },
    ) {
        Column(
            Modifier
                .nestedScroll(nested)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = Spacing.l),
        ) {
            val dot = LocalUiStyle.current.isDot
            if (dot) DotSheetHandle(edge = false) else Handle()
            val dateLine = ViewerText.longDate(item.takenMs, zone, locale)
            Column(Modifier.padding(horizontal = Spacing.l - Spacing.xs)) {
                Column(Modifier.dateTap(onEditDate)) {
                    if (dot) {
                        DotDateLines(item, dateLine, zone, locale, is24h, onEditDate)
                    } else {
                        Text(dateLine ?: "Date unknown", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.semantics { heading() })
                        val time = ViewerText.timeAndZone(item.takenMs, zone, locale, is24h)
                        if (time != null || onEditDate != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (time != null) Text(time, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                // Design 5.10: a separate button; the dialog asks where the date goes (Photos only, the file, a copy).
                                if (onEditDate != null) EditDateButton(onEditDate)
                            }
                        }
                    }
                }
                ViewerText.dateFallback(item.dateSource)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                }
            }
            QuickActions(item, onSetAs, onPrint, onCopyTo, onMoveToVault, onAddToAlbum)

            val fileLine = FileFormatLine.of(item.width, item.height, item.sizeBytes, item.mime, item.name, item.isVideo, rememberSniffed(item)) // formats
            val rows = buildList {
                add(
                    InfoRowData(
                        Icons.AutoMirrored.Outlined.InsertDriveFile,
                        item.name,
                        fileLine,
                        onCopy = { copy("File name", item.name) },
                    ),
                )
                if (item.isVideo) {
                    val d = details
                    val line = ViewerText.videoLine(item.durationMs.takeIf { it > 0 }?.let(::formatDuration), d?.frameRate)
                    val codec = ViewerText.codec(d?.codecMime)
                    if (line != null || codec != null) {
                        add(InfoRowData(Icons.Outlined.Videocam, line ?: codec.orEmpty(), if (line != null) codec else null, onCopy = { copy("Video", listOfNotNull(line, codec).joinToString(", ")) }))
                    }
                } else {
                    val photo = details?.photo
                    when {
                        photo == null -> Unit
                        photo.camera != null || ViewerText.cameraLine(photo) != null -> {
                            val title = photo.camera ?: "Camera"
                            val sub = listOfNotNull(ViewerText.cameraLine(photo), photo.lens).joinToString("\n").ifEmpty { null }
                            add(InfoRowData(Icons.Outlined.CameraAlt, title, sub, onCopy = { copy("Camera", listOfNotNull(photo.camera, sub).joinToString(", ")) }, modifier = fadeIn))
                        }
                        else -> add(InfoRowData(Icons.Outlined.CameraAlt, "No camera details in this file", null, modifier = fadeIn))
                    }
                }
                details?.let { d ->
                    val lat = d.photo.latitude
                    val lon = d.photo.longitude
                    when {
                        !d.locationReadable -> add(
                            InfoRowData(
                                Icons.Outlined.LocationOff,
                                "Location hidden",
                                "${AppInfo.NAME} needs permission to read where this was taken",
                                trailing = { TextButton(onClick = { allowLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) { Text(dotCase("Allow")) } },
                                modifier = fadeIn,
                                // A sentence, not a value: sans under Dot too.
                                subtitleIsValue = false,
                            ),
                        )
                        lat != null && lon != null -> {
                            val text = ViewerText.coordinates(lat, lon)
                            add(
                                InfoRowData(
                                    Icons.Outlined.Place,
                                    text,
                                    null,
                                    onClick = onShowOnMap?.let { show -> { show(lat, lon) } },
                                    onClickLabel = SHOW_ON_MAP,
                                    onCopy = { copy("Location", text) },
                                    trailing = onRemoveLocation?.let { remove ->
                                        {
                                            TextButton(onClick = remove, modifier = Modifier.semantics { contentDescription = RemoveLocationText.ACTION_LABEL }) {
                                                Text(dotCase(RemoveLocationText.ACTION))
                                            }
                                        }
                                    },
                                    modifier = fadeIn,
                                ),
                            )
                        }
                        else -> add(InfoRowData(Icons.Outlined.LocationOff, "No location", null, modifier = fadeIn))
                    }
                }
                val folder = item.relativePath.trimEnd('/').ifEmpty { item.bucket }
                if (folder.isNotEmpty()) {
                    add(
                        InfoRowData(
                            Icons.Outlined.Folder,
                            item.bucket.ifEmpty { folder.substringAfterLast('/') },
                            folder,
                            onClick = onShowInFolder,
                            onCopy = { copy("Folder", "$folder/${item.name}") },
                            trailing = onShowInFolder?.let { open -> { TextButton(onClick = open) { Text(dotCase("Show in folder")) } } },
                        ),
                    )
                }
            }
            InfoRows(if (backupLine != null) rows + InfoRowData(Icons.Outlined.Cloud, backupLine, null) else rows, dot)
            // People (people3): who is in this photo, while People is on (design 5.10).
            if (!item.isVideo) PeopleInPhotoRow(item.id, onOpenPerson = onOpenPerson)
            // Tags (12-25): the photo's tags, suggestions, rating and colour label.
            TagsInfoRow(item, onOpenTag = onOpenTag, onRemoved = onTagRemoved)
        }
    }
}

/** The date and the time line open the same dialog as Edit (U01); nothing without one (an item in Trash). No rounded clip: it would cut the first and last letters. */
private fun Modifier.dateTap(onEditDate: (() -> Unit)?): Modifier =
    if (onEditDate == null) this else clickable(role = Role.Button, onClickLabel = DateEditText.TITLE, onClick = onEditDate)

/** "Edit" beside the time: opens "Change date and time" (dates4). */
@Composable
private fun EditDateButton(onEditDate: () -> Unit) {
    TextButton(onClick = onEditDate, modifier = Modifier.semantics { contentDescription = DateEditText.EDIT_LABEL }) {
        Text(dotCase(DateEditText.EDIT))
    }
}

/**
 * The Dot date block (DESIGN-DOT 5, viewer info sheet): the date in dot type at dot.header ("24 DEC 2026"), heard as
 * the long date, then the weekday, time and zone in mono capitals ("THU / 18:42 / GMT+5:30"), heard as written in
 * Standard, and the Edit button.
 */
@Composable
private fun DotDateLines(item: MediaItem, dateLine: String?, zone: ZoneId, locale: java.util.Locale, is24h: Boolean, onEditDate: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    DotText(
        ViewerText.dotDate(item.takenMs, zone, locale) ?: "DATE UNKNOWN",
        DotType.header,
        color = scheme.onSurface,
        spoken = dateLine ?: "Date unknown",
        heading = true,
        fallback = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(top = Spacing.xs),
    )
    val time = ViewerText.timeAndZone(item.takenMs, zone, locale, is24h)
    if (time != null || onEditDate != null) {
        // A flow, not a row: at a large font the time line takes the whole width and Edit goes under it (core-2) instead of off the screen.
        FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
            if (time != null) {
                Text(
                    ViewerText.dotTime(item.takenMs, zone, locale, is24h).orEmpty(),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.semantics { contentDescription = time },
                )
            }
            if (onEditDate != null) EditDateButton(onEditDate)
        }
    }
}

@Composable
private fun Handle() {
    Box(Modifier.fillMaxWidth().padding(top = ViewerSizes.handleTop, bottom = ViewerSizes.handleBottom), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(width = HANDLE_W, height = HANDLE_H)
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(HANDLE_H / 2)),
        )
    }
}

/** Design 5.10 quick actions: a scrolling row of chips; one whose action the viewer did not pass is disabled. */
@Composable
private fun QuickActions(item: MediaItem, onSetAs: () -> Unit, onPrint: (() -> Unit)?, onCopyTo: () -> Unit, onMoveToVault: (() -> Unit)?, onAddToAlbum: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Spacing.l - Spacing.xs, vertical = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        // albums3: active when the viewer passes the album picker.
        QuickChip("Add to album", Icons.Outlined.PhotoAlbum, enabled = onAddToAlbum != null) { onAddToAlbum?.invoke() }
        // vault3: active when the viewer passes the vault hand-off.
        QuickChip("Move to Vault", Icons.Outlined.Lock, enabled = onMoveToVault != null) { onMoveToVault?.invoke() }
        QuickChip("Copy to", Icons.Outlined.ContentCopy, onClick = onCopyTo)
        if (!item.isVideo) QuickChip("Set as", Icons.Outlined.Wallpaper, onClick = onSetAs)
        if (onPrint != null) QuickChip("Print", Icons.Outlined.Print, onClick = onPrint)
    }
}

@Composable
private fun QuickChip(label: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
        shape = GalleryShape.m,
    )
}

/** What one details row shows and does; [subtitleIsValue] false keeps a sentence in sans under Dot. */
private class InfoRowData(
    val icon: ImageVector,
    val title: String,
    val subtitle: String?,
    val onClick: (() -> Unit)? = null,
    val onClickLabel: String = SHOW_IN_FOLDER,
    val onCopy: (() -> Unit)? = null,
    val trailing: (@Composable () -> Unit)? = null,
    val modifier: Modifier = Modifier,
    val subtitleIsValue: Boolean = true,
)

/**
 * The details rows. Standard: one after another (design 5.10). Dot: one outlined group split by dotted dividers, each
 * icon in an outlined circle, values in mono (DESIGN-DOT 5, "Info sheet").
 */
@Composable
private fun InfoRows(rows: List<InfoRowData>, dot: Boolean) {
    if (!dot) {
        rows.forEach { InfoRow(it.icon, it.title, it.subtitle, it.onClick, it.onClickLabel, it.onCopy, it.trailing, it.modifier) }
        return
    }
    Column(
        Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s),
        verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
    ) {
        rows.forEachIndexed { i, r ->
            DotInfoRow(r, segmentShape(i, rows.size))
        }
    }
}

/** One row: a 24 dp icon and two lines, read as one node by TalkBack; long press copies (design 5.10). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
@Suppress("ModifierParameter") // style rule only: the one call passes every parameter by position, so moving modifier first is churn with no effect
private fun InfoRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: (() -> Unit)? = null,
    onClickLabel: String = SHOW_IN_FOLDER,
    onCopy: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Spacing.touchTarget)
            .then(rowActions(onClick, onClickLabel, onCopy))
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Spacing.l - Spacing.xs, vertical = Spacing.sm - 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(Spacing.icon))
        Spacer(Modifier.width(ViewerSizes.rowIconGap))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
    }
}

/** The Dot form of [InfoRow]: part of the outlined group in [shape], the icon in a 40 dp outlined circle, a mono value line. */
@Composable
private fun DotInfoRow(r: InfoRowData, shape: Shape) {
    val scheme = MaterialTheme.colorScheme
    val stacked = stacksTrailing(LocalDensity.current.fontScale)
    Box(r.modifier.fillMaxWidth().dotSegmentOutline(shape).clip(shape.forDot())) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .then(rowActions(r.onClick, r.onClickLabel, r.onCopy))
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            IconWell(r.icon)
            Column(Modifier.weight(1f)) {
                Text(r.title, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!r.subtitle.isNullOrEmpty()) {
                    val style = if (r.subtitleIsValue) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall
                    Text(r.subtitle, style = style, color = scheme.onSurfaceVariant)
                }
                if (stacked) r.trailing?.invoke()
            }
            if (!stacked) r.trailing?.invoke()
        }
    }
}

/** From this font scale the mono capitals of a row's button take most of the row, so it goes under the text (core-3). */
internal const val STACK_TRAILING_FROM_SCALE = 1.5f

internal fun stacksTrailing(fontScale: Float): Boolean = fontScale >= STACK_TRAILING_FROM_SCALE

/** What a tap on the folder row and on the location row says it does (TalkBack: "double tap to ..."). */
internal const val SHOW_IN_FOLDER = "Show in folder"
internal const val SHOW_ON_MAP = "Show on map"

/** Tap ([clickLabel]: show in folder, show on map; else copy) and long press (copy, when the tap does something else) on a details row, or nothing. */
@OptIn(ExperimentalFoundationApi::class)
private fun rowActions(onClick: (() -> Unit)?, clickLabel: String, onCopy: (() -> Unit)?): Modifier {
    val tap = rowTap(onClick, clickLabel, onCopy) ?: return Modifier
    return Modifier.combinedClickable(
        role = Role.Button,
        onClickLabel = tap.label,
        onLongClickLabel = tap.longLabel,
        onClick = tap.run,
        onLongClick = tap.long,
        // copy() ticks through LocalHaptics, so the Haptics setting rules.
        hapticFeedbackEnabled = false,
    )
}

private val HANDLE_W: Dp = ViewerSizes.handleWidth
private val HANDLE_H: Dp = ViewerSizes.handleHeight

package com.markfoundry.gallery.ui.drives

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.UsbOff
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.drive.BackupCopies
import com.markfoundry.gallery.data.drive.DriveEntry
import com.markfoundry.gallery.data.drive.DriveListing
import com.markfoundry.gallery.data.drive.DriveProblem
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The photo shrinks to this inside its ring while it is selected, like the library's tiles. */
private const val SELECTED_SCALE = 0.88f

/** The listing of the folder at [location] in the entry's cache, or null while nothing has been read. */
internal fun cacheKey(location: DriveLocation, rootDocId: String): String = "${location.tree}|${location.docId(rootDocId)}"

/**
 * One folder of a granted drive: its subfolders as rows, its photos and videos as tiles, read fresh each time the app
 * comes back to the front (a drive may have been plugged or pulled meanwhile). The last listing shows at once while the
 * new one is read. Touch and hold selects; "Copy to phone" copies the selection into the library, one file at a time.
 * Nothing on the drive is ever changed.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun DriveBrowser(
    vm: LibraryViewModel,
    location: DriveLocation,
    driveName: String,
    loader: ImageLoader,
    listings: MutableMap<String, DriveListing>,
    copies: BackupCopies,
    viewerOpen: Boolean,
    onGo: (DriveLocation?) -> Unit,
    onView: (Int) -> Unit,
) {
    val context = LocalContext.current
    val tokens = LocalLookTokens.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val rootDocId = remember(location.tree) { DriveSource.rootDocId(location.tree) }
    val docId = location.docId(rootDocId)
    val key = cacheKey(location, rootDocId)

    var reload by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose {}
    }
    LaunchedEffect(key, reload) {
        listings[key] = withContext(Dispatchers.IO) { DriveSource.children(context, location.tree, docId) }
    }
    val listing = listings[key]
    val folder = (listing as? DriveListing.Ok)?.folder
    val media = remember(folder) { folder?.media.orEmpty() }

    var selected by rememberSaveable(stateSaver = SelectedSaver) { mutableStateOf(emptySet<String>()) }
    // The copy is a job of the app: leaving the folder does not cancel it, and it is still on the card when the user comes back.
    val copy by DriveCopyJob.state.collectAsStateWithLifecycle()
    val copyResult by DriveCopyJob.result.collectAsStateWithLifecycle()
    LaunchedEffect(copyResult) {
        val text = copyResult ?: return@LaunchedEffect
        selected = emptySet()
        vm.refresh()
        DriveCopyJob.resultShown()
        snackbar.showSnackbar(text)
    }
    val selecting = selected.isNotEmpty()
    // What is selected and still there: a folder that lost a file while open does not copy a ghost.
    val chosen = remember(selected, media) { media.filter { it.docId in selected } }

    fun go(next: DriveLocation?) {
        selected = emptySet()
        onGo(next)
    }

    fun toggle(entry: DriveEntry) {
        selected = if (entry.docId in selected) selected - entry.docId else selected + entry.docId
    }

    // Read when it is called, never from a copy taken earlier: the toolbar that calls it is composed by the shell and may
    // still hold the first version of this function (one photo selected) after more were chosen.
    fun startCopy() {
        if (copy != null) return
        val entries = (listings[key] as? DriveListing.Ok)?.folder?.media.orEmpty().filter { it.docId in selected }
        if (entries.isEmpty()) return
        DriveCopyJob.start(context, location.tree, location.title(driveName), entries)
    }

    // The newest handler wins: the viewer's own back is the overlay's, so this one stands down while it is open.
    BackHandler(!viewerOpen) {
        when {
            selecting -> selected = emptySet()
            location.atRoot -> go(null)
            else -> go(location.up())
        }
    }

    val toolbarKey = remember { Any() }
    BarToolbar(toolbarKey, visible = selecting && copy == null) {
        SelectionToolbar(
            primary = ToolbarAction(DriveText.COPY, Icons.Outlined.Download, { startCopy() }),
            actions = emptyList(),
        )
    }

    val repick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            DriveAdd.add(context, uri.toString())
            reload++
        }
    }

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            PushedTopBar(
                title = if (selecting) DriveText.selected(selected.size) else location.title(driveName),
                onBack = { if (selecting) selected = emptySet() else go(if (location.atRoot) null else location.up()) },
                scroll = scroll,
                subtitle = if (selecting || location.atRoot) null else location.path(driveName),
                actions = {
                    if (selecting && media.isNotEmpty()) {
                        ToolbarIconButton(ToolbarAction("Select all", Icons.Outlined.SelectAll, { selected = media.mapTo(HashSet()) { it.docId } }))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            AnimatedVisibility(copy != null, enter = fadeIn(LocalMotion.current.effects()), exit = fadeOut(LocalMotion.current.effects())) {
                CopyCard(copy ?: CopyState(0, 0), onCancel = { DriveCopyJob.stop() })
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    listing == null -> EmptyState(Icons.Outlined.Folder, "Reading ${location.title(driveName)}", tone = EmptyTone.WORKING)
                    listing is DriveListing.Problem && listing.problem == DriveProblem.NOT_CONNECTED -> EmptyState(
                        Icons.Outlined.UsbOff,
                        "${driveName.ifBlank { "The drive" }} is not connected",
                        body = "Plug it in, or put the card back, then try again. Nothing was changed.",
                        actionLabel = "Try again",
                        onAction = { reload++ },
                    )
                    listing is DriveListing.Problem -> EmptyState(
                        Icons.Outlined.Lock,
                        "${AppInfo.NAME} can no longer open this",
                        body = "Android took the permission back. Add the folder or drive again to browse it.",
                        actionLabel = "Add it again",
                        onAction = { repick.launch(null) },
                    )
                    folder != null && folder.entries.isEmpty() -> EmptyState(
                        Icons.Outlined.Folder,
                        if (folder.otherFiles > 0) "No photos or videos here" else "This folder is empty",
                        body = if (folder.otherFiles > 0) DriveText.otherFiles(folder.otherFiles) + "." else null,
                    )
                    folder != null -> FolderGrid(
                        folders = folder.folders,
                        media = media,
                        otherFiles = folder.otherFiles,
                        photos = media.count { !it.isVideo },
                        videos = media.count { it.isVideo },
                        tree = location.tree,
                        copies = copies,
                        loader = loader,
                        selected = selected,
                        selecting = selecting,
                        onFolder = { f -> go(location.into(f.docId, f.name)) },
                        onTile = { i, e ->
                            if (selecting) toggle(e) else onView(i)
                        },
                        onHold = { e ->
                            haptics.perform(HapticFeedbackType.LongPress)
                            toggle(e)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderGrid(
    folders: List<DriveEntry>,
    media: List<DriveEntry>,
    otherFiles: Int,
    photos: Int,
    videos: Int,
    tree: String,
    copies: BackupCopies,
    loader: ImageLoader,
    selected: Set<String>,
    selecting: Boolean,
    onFolder: (DriveEntry) -> Unit,
    onTile: (Int, DriveEntry) -> Unit,
    onHold: (DriveEntry) -> Unit,
) {
    val tokens = LocalLookTokens.current
    val widthPx = LocalWindowInfo.current.containerSize.width
    val bucket = DriveThumbs.bucket(widthPx, tokens.columns)
    // Asked here, in the composition (not inside a remember): marking a folder or lifting the blur redraws the tiles.
    val privateFolders = PrivateBlur.current
    val inset = (Spacing.screenMargin - tokens.gridEdge).coerceAtLeast(0.dp)
    LazyVerticalGrid(
        columns = GridCells.Fixed(tokens.columns),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = tokens.gridEdge, end = tokens.gridEdge, top = Spacing.xs, bottom = Spacing.m),
        horizontalArrangement = Arrangement.spacedBy(tokens.gap),
        verticalArrangement = Arrangement.spacedBy(tokens.gap),
    ) {
        // "No photos or videos" above a list of folders would only say what the folders are for.
        if (media.isNotEmpty() || folders.isEmpty()) {
            full("summary") {
                Text(
                    DriveText.contents(photos, videos),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = inset + Spacing.xs, vertical = Spacing.xs),
                )
            }
        }
        folders.forEachIndexed { i, f ->
            full("f:${f.docId}") {
                SegmentedListItem(
                    headline = f.name,
                    shape = segmentShape(i, folders.size),
                    icon = Icons.Outlined.Folder,
                    onClick = { onFolder(f) },
                    trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    modifier = Modifier.padding(horizontal = inset).padding(bottom = if (i == folders.lastIndex) Spacing.s else 0.dp),
                )
            }
        }
        itemsIndexed(media, key = { _, e -> "m:${e.docId}" }, contentType = { _, _ -> "tile" }) { i, e ->
            val context = LocalContext.current
            val blurred = privateFolders.any && privateFolders.isBlurred(copies.folderKeyOf(tree, e.docId, privateFolders))
            val request = remember(e.docId, bucket, blurred) { thumbRequest(context, tree, e, bucket, blurred) }
            DriveTile(
                entry = e,
                request = request,
                loader = loader,
                selecting = selecting,
                selected = e.docId in selected,
                onClick = { onTile(i, e) },
                onLongClick = { onHold(e) },
            )
        }
        if (otherFiles > 0) {
            full("other") {
                Text(
                    DriveText.otherFiles(otherFiles),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = inset + Spacing.xs, vertical = Spacing.s),
                )
            }
        }
    }
}

private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

private fun thumbRequest(context: Context, tree: String, e: DriveEntry, size: Int, blurred: Boolean): ImageRequest =
    ImageRequest.Builder(context)
        .data(DriveThumb(DriveSource.documentUri(tree, e.docId).toString(), e.isVideo, size, e.modifiedMs xor (e.sizeBytes shl 20), e.providesThumbnail, blurred = blurred))
        .build()

/** One photo or video of a drive: its picture, a play mark for a video, and the selection ring and check. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DriveTile(
    entry: DriveEntry,
    request: ImageRequest,
    loader: ImageLoader,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val tokens = LocalLookTokens.current
    val scheme = MaterialTheme.colorScheme
    val scale by animateFloatAsState(if (selected) SELECTED_SCALE else 1f, LocalMotion.current.spatial(), label = "driveTileScale")
    val shape = photoShape(RoundedCornerShape(tokens.tileCorner))
    val description = (if (entry.isVideo) "Video " else "Photo ") + entry.name
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(tokens.tileAspect)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(scheme.surfaceContainer)
            .then(if (selected) Modifier.border(Spacing.xs / 2, scheme.primary, shape) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .semantics {
                contentDescription = description
                role = Role.Image
                this.selected = selected
            },
    ) {
        // Behind the picture: what shows while it loads, and when this file will not decode.
        Icon(
            if (entry.isVideo) Icons.Outlined.VideoFile else Icons.Outlined.Image,
            contentDescription = null,
            tint = scheme.onSurfaceVariant.copy(alpha = PLACEHOLDER_ALPHA),
            modifier = Modifier.align(Alignment.Center).size(Spacing.icon),
        )
        AsyncImage(
            model = request,
            imageLoader = loader,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (entry.isVideo) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(Spacing.xs).size(Spacing.icon),
            )
        }
        if (selecting) {
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) scheme.primary else Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(Spacing.xs).size(Spacing.icon),
            )
        }
    }
}

private const val PLACEHOLDER_ALPHA = 0.4f

/** Under the top bar while a copy runs: how far it is, with Cancel. */
@Composable
private fun CopyCard(state: CopyState, onCancel: () -> Unit) {
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = Modifier
            .padding(horizontal = Spacing.screenMargin, vertical = Spacing.s)
            .fillMaxWidth()
            .dotOutlined()
            .animateContentSize(),
    ) {
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.sm, bottom = Spacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (state.stopping) "Stopping" else "Copying to this phone", style = MaterialTheme.typography.titleSmall)
                    Text(
                        DriveText.copyProgress(state.done, state.total),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onCancel, enabled = !state.stopping) { Text("Cancel") }
            }
            Spacer(Modifier.height(Spacing.xs))
            LinearProgressIndicator(
                progress = { if (state.total == 0) 0f else state.done.toFloat() / state.total },
                modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s, end = Spacing.s),
            )
        }
    }
}

/** What is selected survives a rotation (document ids are plain strings). */
private val SelectedSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

package com.markfoundry.gallery.ui.drives

import android.net.Uri
import com.markfoundry.gallery.log.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.markfoundry.gallery.AppInfo
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.drive.BackupCopies
import com.markfoundry.gallery.data.drive.DriveCopy
import com.markfoundry.gallery.data.drive.DriveEntry
import com.markfoundry.gallery.data.drive.DriveGrant
import com.markfoundry.gallery.data.drive.DriveGrants
import com.markfoundry.gallery.data.drive.DriveListing
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.DriveStores
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.FormatKind
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.open.ExternalVeil
import com.markfoundry.gallery.ui.open.ExternalViewer
import com.markfoundry.gallery.ui.open.Opened
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.VEIL_PX
import com.markfoundry.gallery.ui.privacy.rememberViewerVeil
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LocationSaver = listSaver<DriveLocation?, String>(save = { it?.flat().orEmpty() }, restore = { DriveLocation.of(it) })

/**
 * Utilities > Drives and folders (route `drives`): the drives and folders the user added, and, below one, its photos and
 * videos. A drive is read through the system's file provider with a permission the user gave to that one folder; the
 * app never sees the rest of the drive, and changes nothing on it. A photo opens in the viewer; a selection copies to
 * this phone.
 */
@Composable
fun DrivesEntry(
    vm: LibraryViewModel,
    settings: AppSettings,
    onBack: () -> Unit,
    onOpenBackup: () -> Unit,
    start: DriveStart? = null,
    onStartUsed: () -> Unit = {},
) {
    val context = LocalContext.current
    // The drives and the backup's choices are read from their files off the main thread, the first time.
    val grantsStore = rememberOpenedStore(DriveStores::grants)
    val grants = grantsStore.valueOr(DriveGrants())
    val backupConfig = rememberOpenedStore(BackupStores::config).valueOr(BackupConfig())
    val backupTree = backupConfig.treeUri
    // Which folder of this phone each copy in "Photos backup" came from, from the backup's ledger, so a blurred folder stays
    // blurred there. Read off the main thread; nothing is blurred by it until it is read, as before.
    val copies by produceState(BackupCopies(selected = backupConfig.albums), backupTree, backupConfig.albums) {
        value = withContext(Dispatchers.IO) { copiesOf(BackupStores.ledger(context), backupConfig) }
    }
    val privateFolders = PrivateBlur.current
    var location by rememberSaveable(stateSaver = LocationSaver) { mutableStateOf<DriveLocation?>(null) }
    var viewerAt by rememberSaveable { mutableStateOf<Int?>(null) }
    val listings = remember { mutableStateMapOf<String, DriveListing>() }
    // One loader for the grid and for the viewer's blurred pages: its memory cache is bounded and goes with the screen.
    val loader = rememberDriveImageLoader()
    // The photo the viewer was opened on is the one tapped (the veil's opened id); every page swiped to is covered if its folder is blurred.
    val viewerVeil = rememberViewerVeil(settings.blurInViewer, viewerAt?.let(Opened::idAt))
    val motion = LocalMotion.current
    val here = location

    // Nothing is judged against a list that has not been read: an empty one would end a visit that is restored.
    if (grantsStore == null) {
        Box(Modifier.fillMaxSize())
        return
    }
    // Asked to open at a folder (Freed up's "Open <drive>"): the drive is added first when it is not in the list, since a visit to a
    // folder that is not in the list ends at once. It is the person's own backup drive and they asked to see it; nothing on it changes.
    var startUsed by rememberSaveable { mutableStateOf(false) }
    var startAdding by remember { mutableStateOf(false) }
    LaunchedEffect(start, grants) {
        if (start == null || startUsed) return@LaunchedEffect
        if (grants.has(start.tree)) {
            startUsed = true
            location = DriveLocation.inside(start.tree, start.folder)
            onStartUsed()
        } else if (!startAdding) {
            startAdding = true
            if (!DriveAdd.add(context, start.tree)) {
                startUsed = true
                onStartUsed()
            }
        }
    }
    // A folder removed from the list ends the visit to it.
    LaunchedEffect(grants, here?.tree) { if (here != null && !grants.has(here.tree)) location = null }

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = here,
            transitionSpec = {
                val deeper = (targetState?.steps?.size ?: -1) > (initialState?.steps?.size ?: -1)
                val slide = if (motion.reduced) 0 else 1
                val enter = fadeIn(motion.effects()) + slideInHorizontally(motion.spatial()) { (if (deeper) it else -it) / 8 * slide }
                val exit = fadeOut(motion.effects()) + slideOutHorizontally(motion.spatial()) { (if (deeper) -it else it) / 8 * slide }
                ContentTransform(enter, exit)
            },
            label = "drivesPage",
        ) { loc ->
            if (loc == null) {
                DriveList(grants, grantsStore, backupTree, onOpen = { location = DriveLocation(it.treeUri) }, onBack = onBack, onOpenBackup = onOpenBackup)
            } else {
                DriveBrowser(
                    vm, loc, grants.grants.firstOrNull { it.treeUri == loc.tree }?.name ?: TreeIds.defaultName(loc.tree),
                    loader, listings, copies, viewerOpen = viewerAt != null,
                    onGo = { location = it },
                    onView = { viewerAt = it },
                )
            }
        }
        val media = here?.let { (listings[cacheKey(it, DriveSource.rootDocId(it.tree))] as? DriveListing.Ok)?.folder?.media }
        val at = viewerAt
        if (here != null && at != null && !media.isNullOrEmpty()) {
            val opened = remember(media, here.tree, copies, privateFolders) { media.mapIndexed { i, e -> opened(here.tree, e, i, copies.folderKeyOf(here.tree, e.docId, privateFolders)) } }
            val veil = remember(viewerVeil, loader) { ExternalVeil(viewerVeil) { o, m -> DriveVeilPicture(o, loader, m) } }
            ExternalViewer(opened, onClose = { viewerAt = null }, startIndex = at, veil = veil)
            BackHandler { viewerAt = null }
        } else if (at != null && (here == null || media.isNullOrEmpty())) {
            LaunchedEffect(Unit) { viewerAt = null }
        }
    }
}

private fun opened(tree: String, e: DriveEntry, index: Int, folder: String): Opened {
    val mime = DriveCopy.mimeOf(e)
    return Opened(
        DriveSource.documentUri(tree, e.docId), mime, e.name, e.sizeBytes.coerceAtLeast(0), FormatSupport.kindOf(mime, e.name), gone = false, index = index,
        folder = folder,
    )
}

/** The ledger's rows of the backup destination as a lookup; an unreadable ledger knows nothing (the path and the backup's folders decide). */
private fun copiesOf(ledger: BackupLedger, config: BackupConfig): BackupCopies {
    val tree = config.treeUri ?: return BackupCopies(selected = config.albums)
    val rows = try {
        ledger.records(BackupTargetIds.saf(tree)).values
    } catch (e: Exception) {
        Log.w("DrivesEntry", "copiesOf: the backup's list could not be read (${e.javaClass.simpleName})")
        emptyList()
    }
    return BackupCopies.of(rows, config.albums)
}

/** The blurred tile of a covered page: the drive's picture, blurred (the sharp one is never made visible). */
@Composable
private fun DriveVeilPicture(o: Opened, loader: ImageLoader, modifier: Modifier) {
    val context = LocalContext.current
    val request = remember(o.uri, o.sizeBytes) {
        ImageRequest.Builder(context)
            .data(DriveThumb(o.uri.toString(), o.kind == FormatKind.VIDEO, VEIL_PX, o.sizeBytes, blurred = true))
            .build()
    }
    AsyncImage(model = request, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier)
}

/** The drives and folders that were added, a row to add one, and a way to the backup. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DriveList(
    grants: DriveGrants,
    store: JsonFileState<DriveGrants>,
    backupTree: String?,
    onOpen: (DriveGrant) -> Unit,
    onBack: () -> Unit,
    onOpenBackup: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var removing by remember { mutableStateOf<DriveGrant?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) scope.launch {
            if (!DriveAdd.add(context, uri.toString())) snackbar.showSnackbar("Android would not keep access to that folder. Try another.")
        }
    }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { PushedTopBar("Drives and folders", onBack, scroll) },
    ) { padding ->
        if (grants.grants.isEmpty()) {
            EmptyState(
                Icons.Outlined.Usb,
                "No drives or folders yet",
                Modifier.padding(padding),
                body = "Choose a USB drive, memory card or any folder. ${AppInfo.NAME} can then show its photos and videos and copy the ones you pick to this phone. Browsing and copying never change anything on the drive.",
                actionLabel = "Add a drive or folder",
                onAction = { pick.launch(null) },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, top = padding.calculateTopPadding(), bottom = Spacing.m),
                verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
            ) {
                item(key = "intro") {
                    Text(
                        "${AppInfo.NAME} shows what is in these and copies what you pick to this phone. Browsing and copying never change anything on a drive.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.s),
                    )
                }
                itemsIndexed(grants.grants, key = { _, g -> g.treeUri }) { i, g ->
                    SegmentedListItem(
                        headline = g.name,
                        supporting = DriveText.where(g.treeUri),
                        shape = segmentShape(i, grants.grants.size + 1),
                        icon = if (TreeIds.isPhoneStorage(g.treeUri)) Icons.Outlined.Folder else Icons.Outlined.Usb,
                        onClick = { onOpen(g) },
                        trailing = { ToolbarIconButton(ToolbarAction("Remove ${g.name}", Icons.Outlined.Close, { removing = g })) },
                    )
                }
                item(key = "add") {
                    SegmentedListItem(
                        headline = "Add a drive or folder",
                        shape = segmentShape(grants.grants.size, grants.grants.size + 1),
                        icon = Icons.Outlined.Add,
                        onClick = { pick.launch(null) },
                    )
                }
                item(key = "backup") {
                    SegmentedListItem(
                        headline = "Backup",
                        supporting = "Copy new photos to a drive or folder",
                        shape = segmentShape(0, 1),
                        icon = Icons.Outlined.Backup,
                        onClick = onOpenBackup,
                        trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        modifier = Modifier.padding(top = Spacing.m),
                    )
                }
            }
        }
    }

    removing?.let { grant ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${grant.name}?") },
            text = { Text("${AppInfo.NAME} stops showing it here. Nothing on the drive is changed, and you can add it again any time.") },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        removing = null
                        val rest = grants.remove(grant.treeUri)
                        store.update { it.remove(grant.treeUri) }
                        // The system's permission goes back unless the backup still writes through it.
                        if (DriveGrants.canRelease(grant.treeUri, rest, backupTree)) scope.launch(Dispatchers.IO) { SafGrants.release(context, grant.treeUri) }
                    },
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

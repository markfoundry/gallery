package com.markfoundry.gallery.ui.cloudlib

import android.graphics.ImageDecoder
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.markfoundry.gallery.backup.cloud.removal.CloudDeletes
import com.markfoundry.gallery.settings.ViewerBackground
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ViewerToolbar
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.DotDivider
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DotSeekBar
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.OnBlack
import com.markfoundry.gallery.ui.components.dot.Slider
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.components.formatDuration
import com.markfoundry.gallery.ui.privacy.BlurredViewerPage
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.RevealWords
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.StripSizes
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.viewer.DismissMath
import com.markfoundry.gallery.ui.viewer.PageActions
import com.markfoundry.gallery.ui.viewer.PreviewStripSlot
import com.markfoundry.gallery.ui.viewer.TOP_SCRIM_HEIGHT
import com.markfoundry.gallery.ui.viewer.ViewerColors
import com.markfoundry.gallery.ui.viewer.ViewerDecodeSize
import com.markfoundry.gallery.ui.viewer.ViewerSystemBars
import com.markfoundry.gallery.ui.viewer.ViewerTopBar
import com.markfoundry.gallery.ui.viewer.ZoomLimits
import com.markfoundry.gallery.ui.viewer.ZoomState
import com.markfoundry.gallery.ui.viewer.bottomScrim
import com.markfoundry.gallery.ui.viewer.rememberPreviewStrip
import com.markfoundry.gallery.ui.viewer.rememberZoomState
import com.markfoundry.gallery.ui.viewer.topScrim
import com.markfoundry.gallery.ui.viewer.viewerColors
import com.markfoundry.gallery.ui.viewer.zoomGestures
import com.markfoundry.gallery.vault.android.VaultSecureWindow
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.library.CloudLibrary
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.OpenResult
import com.markfoundry.sealedbucket.backup.cloud.library.PhonePlace
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import java.nio.ByteBuffer
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** What the viewer can open besides itself. */
class CloudViewerNav(
    val openBackup: () -> Unit = {},
    /** The Stop of "A backup is going" in the restore sheet (the backup's own stop). */
    val stopBackup: () -> Unit = {},
    /** The Vault's own lock screen, for a covered page when the Vault has only a PIN (`RevealGate`); null when it cannot be opened from here. */
    val openVault: (() -> Unit)? = null,
)

/**
 * The Cloud library's viewer (design 1 B, route `cloud-viewer`): black, a pager over the ids the list showed, pinch and double tap to zoom, swipe
 * down to close. A page shows its thumbnail at once; a photo replaces it only when every chunk opened and passed its check, with a pill that says how
 * far it is; a video plays through the cloud video source and seeks. A failure says why on the page (damaged, missing, no room, offline, mobile data
 * with its size) and offers the one button that helps. Only the settled page is opened, and nothing is opened while the screen is off. Nothing
 * decrypted is written to a file by this screen: a photo is decoded from memory (or from the engine's own cache file, which is closed after).
 *
 * A page of a private entry follows the page-cover rule of docs/PRIVATE-BLUR.md ([CloudVeil]): only the item the user opened by a tap is shown at
 * once (unless [blurInViewer]); a page reached by swiping shows its blurred thumbnail with "Blurred. Tap to show", opens nothing, plays nothing and
 * offers no Info until the Vault's lock agrees. [restored]: the viewer came back after the process ended, so no item was opened by a tap in it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudViewerScreen(
    library: CloudLibrary,
    restore: RestoreQueue,
    opened: List<String>,
    startIndex: Int,
    nav: CloudViewerNav,
    onBack: () -> Unit,
    // "Blur also in the viewer until tapped" (Settings > Privacy): the item opened by a tap is covered too.
    blurInViewer: Boolean,
    restored: Boolean,
    doubleTapPercent: Int = 250,
    // The object id of the page the pager settled on: the shell keeps it (only the id) so the viewer comes back on it after the process ended.
    onShown: (String) -> Unit = {},
    // Share link (sealed-bucket/spec/WEB_SHARING.md section 7) for the page shown; null where links cannot be made.
    sharing: ShareSheetParts? = null,
    // The actions the opener puts first for the page shown (Photos: "Put back on this phone" while the file is in Trash).
    first: (id: String) -> List<ToolbarAction> = { emptyList() },
    // What the opener knows to be gone from the bucket though the list does not say so (Photos: the look after a move found the copy missing).
    lostToo: (id: String) -> Boolean = { false },
    // A line the opener puts at the top of Info for the page shown (Photos: the original is only in the bucket).
    infoNote: (id: String) -> String? = { null },
    // The ids the opener knows to be in the bucket though the list saved on this phone may not name them yet (Photos: what this phone moved).
    expected: (id: String) -> Boolean = { false },
    // When the opener's knowledge of an expected id dates from (Photos: when it was moved): a list read before that is no verdict on it.
    since: (id: String) -> Long = { 0 },
    // "Try again" over a page whose item could not be looked up in the bucket: the opener reads the bucket's list again.
    recheck: () -> Unit = {},
    // "Remove location when sharing" (Settings > Privacy), for Send.
    stripLocationOnShare: Boolean = false,
    // "Preview strip" (Settings > Viewer), as in the Photos viewer.
    previewStrip: Boolean = true,
    // Delete from cloud for the page shown; null where the viewer offers none.
    deletes: CloudDeletes? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    // The pages are what the viewer was opened over, less what was deleted from here (the list keeps it until the request is applied).
    var gone by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val ids = remember(opened, gone) { if (gone.isEmpty()) opened else opened - gone.toHashSet() }
    val pager = rememberPagerState(startIndex.coerceIn(0, (ids.size - 1).coerceAtLeast(0))) { ids.size }
    var chrome by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf<String?>(null) }
    // The ids a restore was asked for: the sheet of design 1 C reads them.
    var asking by remember { mutableStateOf<List<String>?>(null) }
    // The id a link is being made of.
    var sharingId by remember { mutableStateOf<String?>(null) }
    // The bin as it was when Delete was tapped: the confirm sheet is about that item, whatever the pager does.
    var deleting by remember { mutableStateOf<ViewerBin?>(null) }
    // What Send was asked for (docs/CLOUD_SEND.md): the page shown when it was tapped.
    var sending by remember { mutableStateOf<SendChoice?>(null) }
    var drag by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableFloatStateOf(1f) }
    var crossed by remember { mutableStateOf(false) }
    val zoom = rememberZoomState()
    val player = rememberCloudPlayer(library)
    val dismissPx = with(density) { DismissMath.DISMISS_DP.dp.toPx() }
    val flingPx = with(density) { DismissMath.FLING_DP_PER_S.dp.toPx() }
    val colors = viewerColors(ViewerBackground.BLACK)
    val state by library.state.collectAsStateWithLifecycle()
    val rows = remember(state) { CloudViewerModel.rowsOf(state) }
    // Mobile data is a tap for one file: the ids it was given for.
    val allowed = remember { mutableStateOf(emptySet<String>()) }
    // The item the user opened by a tap, pinned once when the viewer opens (kept across a turn of the phone): the route's saved id follows the page
    // swiped to, so it is never read for this. After the process ended there is none, and the saved pin itself is cleared (CloudVeil.opened).
    val pin = rememberSaveable { mutableStateOf(if (restored) null else opened.getOrNull(startIndex)) }
    if (restored && pin.value != null) pin.value = null
    val openedId = CloudVeil.opened(restored, pin.value)
    val veil = rememberCloudVeil(blurInViewer, openedId)
    val revealGate = rememberRevealGate(nav.openVault) { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    val currentId = ids.getOrNull(pager.currentPage)
    val currentFacts = rememberFacts(library, rows, currentId, lostToo, state, expected, since)
    val currentLost = currentFacts?.lost != false
    val currentCovered = currentId != null && veil.covers(currentId, currentFacts?.isPrivate != false)
    // A covered page shows no name or folder: Info closes with it (the app was left, so a page shown by a tap is covered again).
    LaunchedEffect(currentCovered) { if (currentCovered) info = null }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val awake = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
    // The posters follow the visit's rule for mobile data; only the page whose own file was allowed asks for its poster over it too (CloudThumb.meteredOk).
    val loader = rememberCloudImageLoader(library.thumbs, allowMetered = false, epoch = 0, awake = awake)
    // Whether the screen is on, as state: what plays follows it.
    val started = remember { mutableStateOf(awake()) }

    // Only the settled page plays; swiping away stops the old video at once. A video the last check found missing is not asked for, and a covered page
    // plays nothing: its video is bound once it is shown, and let go when it is covered again.
    val rowsNow by rememberUpdatedState(rows)
    val shownNow by rememberUpdatedState(onShown)
    // A page the opener vouches for has no facts until the bucket's list names it: its video is bound again when they come.
    // By the settled page, as the binding is: a drag let go back on the same video changes the current page for a moment, not this.
    val settledId = ids.getOrNull(pager.settledPage)
    val settledFacts = rememberFacts(library, rows, settledId, lostToo, state, expected, since)
    val bindKey by rememberUpdatedState(CloudViewerModel.bindKey(settledId != null && expected(settledId), settledFacts != null))
    LaunchedEffect(pager, ids, veil) {
        snapshotFlow { pager.settledPage to bindKey }.collectLatest { (page, _) ->
            val id = ids.getOrNull(page)
            id?.let(shownNow)
            val facts = id?.let { ViewerFacts.of(rowsNow, it) ?: ViewerFacts.of(library.details(it), PrivateBlur.current) }
            val video = id?.takeIf { facts?.isVideo == true && !facts.lost }
            val isPrivate = facts?.isPrivate != false
            // While the screen is off the player is held where it is ([CloudPlayer.hold]); when it comes back the page is asked again.
            bindEach(snapshotFlow { if (!started.value) HELD else video?.takeUnless { veil.covers(it, isPrivate) } }, library.originals::onPhone) { playing, phone ->
                player.bind(playing, playing != null && playing in allowed.value, phone = phone)
            }
        }
    }
    // A video does not keep playing, or loading, behind a locked screen: the player lets go of its source and keeps its place.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        started.value = false
        player.hold()
    }
    // Each return to the screen after it went off: a photo whose open was cut short then (the visit's session closed under it) opens again.
    var returns by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (!started.value) {
            started.value = true
            returns++
        }
    }
    // The preview strip of the Photos viewer over the same ids: thumbnails only (CloudStrip.kt). Shown for two items or more.
    val strip = if (previewStrip) rememberPreviewStrip(pager) else null
    val stripSlot = strip?.takeIf { ids.size > 1 }
    val stripPaper = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb()
    val stripInk = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val stripItems = remember(ids, rows, loader, stripPaper, stripInk, returns, lostToo) {
        CloudStripItems(ids, { ViewerFacts.of(rows, it) }, lostToo, loader, context, stripPaper, stripInk, returns)
    }
    // What sits above the toolbar on a page (the video bar, the opening pill) sits above the strip too.
    val lift = if (stripSlot != null) StripSizes.strip else 0.dp
    BackHandler(onBack = onBack)
    ViewerSystemBars(visible = chrome, lightIcons = colors.lightIcons)

    val dragState = rememberDraggableState { d ->
        drag += d
        val past = DismissMath.pastThreshold(drag, dismissPx)
        if (past && !crossed) haptics.perform(HapticFeedbackType.GestureThresholdActivate)
        crossed = past
    }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { height = it.height.toFloat().coerceAtLeast(1f) }
            .background(colors.background.copy(alpha = DismissMath.backgroundAlpha(drag, height))),
    ) {
        HorizontalPager(
            state = pager,
            key = { ids.getOrNull(it) ?: it },
            userScrollEnabled = !zoom.zoomed,
            beyondViewportPageCount = 0,
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    dragState,
                    Orientation.Vertical,
                    enabled = !zoom.zoomed,
                    onDragStopped = { velocity ->
                        if (DismissMath.shouldDismiss(drag, velocity, dismissPx, flingPx)) {
                            onBack()
                        } else {
                            animate(drag, 0f, animationSpec = motion.spatial()) { v, _ -> drag = v }
                        }
                        crossed = false
                    },
                )
                .graphicsLayer {
                    val s = DismissMath.scale(drag, height)
                    scaleX = s
                    scaleY = s
                    translationY = drag
                },
        ) { page ->
            val id = ids.getOrNull(page) ?: return@HorizontalPager
            val facts = rememberFacts(library, rows, id, lostToo, state, expected, since) ?: run {
                // A photo the opener knows, while the bucket's list is read: loading, never "not in the bucket".
                if (expected(id)) LoadingPage(id, loader, returns)
                return@HorizontalPager
            }
            // An entry of a private folder holds the secure window (no screenshot, a blank Recents card) while its page is on screen, as the Photos viewer does.
            if (facts.isPrivate) VaultSecureWindow()
            if (veil.covers(id, facts.isPrivate)) {
                CoveredPage(id, facts, loader, returns, onReveal = { if (veil.needsGate(id)) revealGate.request(RevealWords.one(facts.isVideo)) { veil.reveal(id) } else veil.reveal(id) })
                return@HorizontalPager
            }
            val isCurrent = page == pager.currentPage
            val onScreen = page == pager.currentPage || page == pager.settledPage
            val allow = id in allowed.value
            val onAllow = {
                allowed.value = allowed.value + id
                if (facts.isVideo) player.allowMetered(id)
            }
            if (facts.isVideo) {
                CloudVideoPage(library, loader, player, id, facts, isCurrent, allow, returns, chrome, lift, colors, { chrome = !chrome }, onAllow, nav.openBackup, recheck)
            } else {
                CloudPhotoPage(library, loader, id, facts, isCurrent, onScreen, allow, returns, awake, if (isCurrent) zoom else null, ZoomLimits.doubleTapScale(doubleTapPercent), lift, colors, { chrome = !chrome }, onAllow, nav.openBackup, onBack, recheck)
            }
        }

        strip?.let { CloudScrubPreview(it, stripItems, colors.background) }

        val chromeAlpha = DismissMath.chromeAlpha(drag, with(density) { DismissMath.CHROME_FADE_DP.dp.toPx() })
        AnimatedVisibility(
            visible = chrome && currentId != null,
            enter = fadeIn(motion.effects()),
            exit = fadeOut(motion.effects()),
            modifier = Modifier.align(Alignment.TopCenter).graphicsLayer { alpha = chromeAlpha },
        ) {
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(TOP_SCRIM_HEIGHT).background(topScrim(colors)))
                ViewerTopBar(
                    title = CloudViewerText.title(currentFacts?.takenMs ?: 0),
                    subtitle = "",
                    page = pager.currentPage,
                    itemId = pager.currentPage.toLong(),
                    colors = colors,
                    favorite = null,
                    menu = emptyList(),
                    onBack = onBack,
                    onFavorite = {},
                )
            }
        }
        if (stripSlot != null) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { alpha = chromeAlpha }
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = Spacing.barHeight + Spacing.barBottom + Spacing.xs),
            ) {
                PreviewStripSlot(stripSlot, { chrome && currentId != null && !zoom.zoomed && drag == 0f }, stripItems, colors)
            }
        }
    }

    val bin = remember(state, currentId) { CloudViewerDelete.bin(state, currentId) }
    val toolbarKey = remember { Any() }
    BarToolbar(toolbarKey, visible = chrome && currentId != null && drag == 0f) {
        val id = currentId ?: return@BarToolbar
        val actions = first(id) + listOf(
                // A covered page restores nothing: the copy would land sharp where its folder is not marked (Pictures/Restored, another phone),
                // without the lock, as Copy to folder would (docs/PRIVATE-BLUR.md).
                ToolbarAction(CloudViewerText.RESTORE, Icons.Outlined.Download, { asking = listOf(id) }, enabled = !currentLost && !currentCovered),
                // The file itself to another app: off where Restore is off (not in the bucket, or a covered page), and asked again of the page when tapped.
                ToolbarAction(CloudSendText.SEND, Icons.Outlined.Share, { sending = SendChoice.ofPage(id, currentFacts, currentCovered) }, enabled = !currentLost && !currentCovered),
                ToolbarAction(CloudViewerText.INFO, Icons.Outlined.Info, { info = id }, enabled = !currentCovered),
            ) + listOfNotNull(
                // Only an item in the bucket has a link, and a covered page shares nothing until it is shown (as Restore).
                sharing?.let { ToolbarAction(ShareWords.TITLE, Icons.Outlined.Link, { sharingId = id }, enabled = !currentLost && !currentCovered) },
                // Opens the confirm sheet only. As the library's bin, so a covered or lost item has it too: the sheet names nothing.
                deletes?.let { ToolbarAction(CloudLibraryPage.deleteLabel(bin.off), Icons.Outlined.Delete, { deleting = bin }, enabled = bin.item != null, destructive = true) },
            )
        // Off while the strip shows another picture than the page the actions would take (PageActions).
        ViewerToolbar(actions = PageActions.guard(actions) { PageActions.steady(strip, pager) }, onBlack = true)
    }

    // Not for a frame over a page that was just covered (the effect above clears it a frame later).
    info?.takeUnless { currentCovered }?.let { id ->
        ModalBottomSheet(onDismissRequest = { info = null }) {
            CloudInfoSheet(library, id, note = infoNote(id), onRestore = {
                info = null
                asking = listOf(it)
            })
        }
    }
    val asked = deleting
    val doomed = asked?.item
    if (deletes != null && doomed != null) {
        DeleteSheet(
            deletes, listOf(doomed), librarySize = asked.librarySize,
            onDismiss = { deleting = null },
            onAsked = {
                deleting = null
                val next = CloudViewerDelete.pageAfter(ids, doomed.id)
                if (next == null) {
                    onBack()
                } else {
                    zoom.reset()
                    gone = ArrayList(gone + doomed.id)
                    pager.requestScrollToPage(next)
                }
            },
            askCount = false,
            pictures = { ConfirmPicture(stripThumb(doomed.id, ViewerFacts.of(rows, doomed.id), lostToo(doomed.id), CONFIRM_PX, stripPaper, stripInk, returns), loader) },
        )
    }
    asking?.let { chosen -> RestoreSheet(restore, chosen, onDismiss = { asking = null }, onStopBackup = nav.stopBackup, onStarted = { asking = null }) }
    sharingId?.let { id -> if (sharing != null) ShareSheet(sharing, listOf(id), onDismiss = { sharingId = null }, onOpenBackup = nav.openBackup) }
    sending?.let { choice -> CloudSendSheet(library, choice, stripLocationOnShare, onDismiss = { sending = null }) }
}

/**
 * The facts of [id] from the list now; when the list does not name it, from the entry (a viewer opened before the list is read, or on an id the list has
 * since lost); null while that is read, so nothing is opened for an item that is not known to be a photo or a video.
 */
@Composable
private fun rememberFacts(
    library: CloudLibrary,
    rows: LibraryRows?,
    id: String?,
    lostToo: (String) -> Boolean,
    state: LibraryState,
    expected: (String) -> Boolean,
    since: (String) -> Long,
): ViewerFacts? = rememberListed(library, rows, id, state, id != null && expected(id), id?.let(since) ?: 0)?.lostIf(id != null && lostToo(id))

/** [rememberFacts] as the list and the entry say it, before what the opener knows. */
@Composable
private fun rememberListed(library: CloudLibrary, rows: LibraryRows?, id: String?, state: LibraryState, expected: Boolean, sinceMs: Long): ViewerFacts? {
    // Named by no list: for an item the opener knows, that is a verdict only once the bucket was asked in this visit.
    return CloudViewerModel.listed(rememberSaved(library, rows, id), state, expected, sinceMs)
}

/** The facts of [id] from the list shown, else from the list saved on this phone; [ViewerFacts.GONE] when neither names it. */
@Composable
private fun rememberSaved(library: CloudLibrary, rows: LibraryRows?, id: String?): ViewerFacts? {
    val known = remember(rows, id) { if (id == null) ViewerFacts.GONE else ViewerFacts.of(rows, id) }
    if (known != null) return known
    val read by produceState<EntryRead?>(null, id) { value = EntryRead(id, id?.let { library.details(it) }) }
    // The folders marked private now are read here, in the composition: marking one draws the page again.
    val folders = PrivateBlur.current
    // Only the answer for this id: after a swipe the last page's answer is still held until this one's comes, and it is not this page's.
    return read?.takeIf { it.id == id }?.let { ViewerFacts.of(it.entry, folders) ?: ViewerFacts.GONE }
}

/**
 * A page the opener vouches for while the bucket's list is read: its kept preview under the ring, never "not in the bucket". The preview is
 * the blurred one: whether the item is private is not known before its facts are.
 */
@Composable
private fun LoadingPage(id: String, loader: coil3.ImageLoader, returns: Int) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val paper = scheme.surfaceContainerHigh.toArgb()
    val ink = scheme.onSurfaceVariant.toArgb()
    val poster = remember(id, paper, ink, returns) {
        ImageRequest.Builder(context).data(CloudViewerModel.loadingPoster(id, POSTER_PX, paper, ink, returns)).build()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AsyncImage(model = poster, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        CircularProgressIndicator()
    }
}

/** What [CloudLibrary.details] answered for a page (null inside: the list does not name it). */
private class EntryRead(val id: String?, val entry: CloudEntry?)

/**
 * A page that is still covered ([CloudVeil]): the blurred thumbnail with "Blurred. Tap to show", as the Photos viewer draws one. Nothing of the
 * original is asked for, opened or played here; the thumbnail is always the blurred one.
 */
@Composable
private fun CoveredPage(id: String, facts: ViewerFacts, loader: coil3.ImageLoader, returns: Int, onReveal: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val paper = scheme.surfaceContainerHigh.toArgb()
    val ink = scheme.onSurfaceVariant.toArgb()
    val poster = remember(id, facts, paper, ink, returns) {
        ImageRequest.Builder(context).data(CloudThumb(id, POSTER_PX, isPrivate = true, facts.isVideo, facts.hasThumb, paper, ink, wake = returns, phone = facts.onPhone)).build()
    }
    // The page's kind for its words ("Blurred video"); no name, folder or address of the file is in it.
    val item = remember(id, facts.isVideo) { CloudTiles.coverItem(id, facts.isVideo) }
    BlurredViewerPage(item, onReveal, picture = { m ->
        AsyncImage(model = poster, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Fit, modifier = m)
    })
}

@Composable
private fun rememberCloudPlayer(library: CloudLibrary): CloudPlayer {
    val context = LocalContext.current
    val player = remember(library) { CloudPlayer(context.applicationContext, library) }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}

@Composable
private fun CloudPhotoPage(
    library: CloudLibrary,
    loader: coil3.ImageLoader,
    id: String,
    facts: ViewerFacts,
    isCurrent: Boolean,
    // The page the pager shows or is settled on: during a swipe that is two pages, and both keep their photos until it ends.
    onScreen: Boolean,
    allow: Boolean,
    // How many times the screen came back after it went off ([awake] false meanwhile): a photo that is not open yet is asked for again then.
    returns: Int,
    awake: () -> Boolean,
    zoom: ZoomState?,
    doubleTap: Float,
    lift: Dp,
    colors: ViewerColors,
    onTap: () -> Unit,
    onAllow: () -> Unit,
    onOpenBackup: () -> Unit,
    onClose: () -> Unit,
    onRecheck: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val screenPx = with(density) { max(configuration.screenWidthDp, configuration.screenHeightDp).dp.roundToPx() }
    var tries by remember(id) { mutableIntStateOf(0) }
    var page by remember(id, allow, tries) { mutableStateOf<PhotoPage>(PhotoPage.Opening(0, facts.sizeBytes)) }
    var image by remember(id, allow, tries) { mutableStateOf<ImageBitmap?>(null) }
    // A page that left the screen lets go of its photo (up to 64 MB) at once, by the phone viewer's rule. Nothing is decoded ahead here,
    // so no page but the one on screen holds one; coming back to it opens it again.
    val keeps = ViewerDecodeSize.keepsFull(onScreen, appInFront = false)
    LaunchedEffect(keeps) { if (!keeps) image = null }
    val scheme = MaterialTheme.colorScheme
    val paper = scheme.surfaceContainerHigh.toArgb()
    val ink = scheme.onSurfaceVariant.toArgb()
    // A private entry is blurred here too until the photo itself has opened ("Opening one shows it"): the sharp thumbnail never goes into the cache.
    val poster = remember(id, facts, paper, ink, allow, returns) {
        ImageRequest.Builder(context).data(CloudThumb(id, POSTER_PX, facts.isPrivate, false, facts.hasThumb, paper, ink, meteredOk = allow, wake = returns, phone = facts.onPhone)).build()
    }
    val state = zoom
    LaunchedEffect(state, image) {
        val bitmap = image
        if (state != null && bitmap != null) state.imageSize = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
    }
    // Only the settled page is opened; a photo already open stays. A lost item asks nothing of the bucket.
    val factsNow by rememberUpdatedState(facts)
    LaunchedEffect(id, allow, tries, isCurrent, facts.lost, returns) {
        val facts = factsNow
        if (facts.lost) {
            page = PhotoPage.Notice(CloudViewerModel.lostNotice(facts))
            return@LaunchedEffect
        }
        if (!isCurrent || image != null || !awake()) return@LaunchedEffect
        page = PhotoPage.Opening(0, facts.sizeBytes)
        // The phone's own file first (docs/CLOUD_BACKUP.md 13.9): nothing is asked of the bucket for it; one that does not decode is the bucket's again,
        // and if that cannot be read either the page says the phone's copy cannot be shown (not "not saved on this phone").
        val phoneUri = library.originals.onPhone(id)
        phoneUri?.let { uri -> decodePhone(context, uri, screenPx) }?.let { bitmap ->
            image = bitmap
            page = PhotoPage.Shown
            return@LaunchedEffect
        }
        val result = library.originals.photo(id, allow) { done, total -> page = PhotoPage.Opening(done, total) }
        page = when (result) {
            is OpenResult.Failed ->
                CloudViewerModel.noticeFor(result.why, result.refused, result.needBytes, false, facts.sizeBytes, phoneCopy = phoneUri != null)?.let { PhotoPage.Notice(it) } ?: page
            is OpenResult.InMemory, is OpenResult.InCache -> {
                // The engine's cache file goes whatever happens to the page (a swipe cancels this effect during the decode).
                val bitmap = try {
                    decodePhoto(result, screenPx)
                } finally {
                    (result as? AutoCloseable)?.close()
                }
                if (bitmap == null) {
                    PhotoPage.Notice(ViewerNotice(CloudViewerText.DAMAGED))
                } else {
                    image = bitmap
                    PhotoPage.Shown
                }
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { if (state != null && state.container != it.toSize()) { state.container = it.toSize(); state.reset() } }
            .semantics {
                contentDescription = CloudViewerText.pageLabel(false, facts.takenMs)
                if (state != null) {
                    customActions = listOf(
                        CustomAccessibilityAction("Zoom in") { state.stepZoom(scope, true, doubleTap); true },
                        CustomAccessibilityAction("Zoom out") { state.stepZoom(scope, false, doubleTap); true },
                        CustomAccessibilityAction("Close") { onClose(); true },
                    )
                }
            }
            .pointerInput(id, state) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { p -> state?.doubleTap(scope, p - Offset(size.width / 2f, size.height / 2f), doubleTap) },
                )
            }
            .pointerInput(id, state) { if (state != null) zoomGestures(state, scope) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (state != null) {
                        scaleX = state.scale
                        scaleY = state.scale
                        translationX = state.offset.x
                        translationY = state.offset.y
                    }
                },
        ) {
            val bitmap = image
            if (bitmap != null) {
                Image(bitmap, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                AsyncImage(model = poster, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        when (val p = page) {
            is PhotoPage.Opening -> if (isCurrent && image == null) OpeningPill(p, facts.sizeBytes, colors, Modifier.align(Alignment.BottomCenter).padding(bottom = lift))
            // A lost page's notice follows its facts now (could not be checked, refused, gone), not the ones the effect last ran with.
            is PhotoPage.Notice -> Notice(CloudViewerModel.pageNotice(facts, p.notice), colors, onAction = { action ->
                when (action) {
                    NoticeAction.OPEN_ON_MOBILE_DATA -> onAllow()
                    NoticeAction.TRY_AGAIN -> CloudViewerModel.tryAgain(facts.unchecked, onRecheck) { tries++ }
                    NoticeAction.OPEN_BACKUP -> onOpenBackup()
                }
            })
            PhotoPage.Shown -> Unit
        }
    }
}

/** The phone's own file of a photo ([uri], a content address) decoded at about the screen's size; null when it cannot be read or is not a picture. */
private suspend fun decodePhone(context: android.content.Context, uri: String, screenPx: Int): ImageBitmap? = decodedOffMain {
    val source = ImageDecoder.createSource(context.contentResolver, android.net.Uri.parse(uri))
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.setTargetSampleSize(ViewerDecodeSize.sample(info.size.width, info.size.height, screenPx))
    }.asImageBitmap()
}

/** What [decode] makes of a file of the phone, run off the main thread (an I/O thread); null when it cannot be read or is not a picture, in any way. */
internal suspend fun <T : Any> decodedOffMain(decode: () -> T?): T? = withContext(Dispatchers.IO) {
    try {
        decode()
    } catch (e: java.io.IOException) {
        null
    } catch (e: RuntimeException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

/** The photo [result] decoded from memory (or from the engine's own cache file) at about the screen's size; null when it is not a picture. */
private suspend fun decodePhoto(result: OpenResult, screenPx: Int): ImageBitmap? = withContext(Dispatchers.Default) {
    try {
        val source = when (result) {
            is OpenResult.InMemory -> ImageDecoder.createSource(ByteBuffer.wrap(result.bytes))
            is OpenResult.InCache -> ImageDecoder.createSource(result.file)
            is OpenResult.Failed -> return@withContext null
        }
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setTargetSampleSize(ViewerDecodeSize.sample(info.size.width, info.size.height, screenPx))
        }.asImageBitmap()
    } catch (e: java.io.IOException) {
        null
    } catch (e: RuntimeException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

/** "Opening 4.2 MB, 40%" over the thumbnail, a polite live region that says "Opening, 40 percent". */
@Composable
private fun OpeningPill(page: PhotoPage.Opening, sizeBytes: Long, colors: ViewerColors, modifier: Modifier) {
    OnBlack {
        val total = if (page.total > 0) page.total else sizeBytes
        val percent = page.percent
        Text(
            CloudViewerText.opening(total, percent),
            style = MaterialTheme.typography.labelLarge,
            color = colors.content,
            modifier = modifier
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = ABOVE_TOOLBAR)
                .background(colors.scrim.copy(alpha = PILL_ALPHA), CircleShape)
                .dotOutlined(CircleShape)
                .padding(horizontal = Spacing.m, vertical = Spacing.s)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = CloudViewerText.openingSpoken(percent)
                },
        )
    }
}

/** Words over a page and the one button that helps. The page is always black: under Dot the notice gets the dark scheme. */
@Composable
private fun Notice(notice: ViewerNotice, colors: ViewerColors, onAction: (NoticeAction) -> Unit) {
    OnBlack {
        Column(
            Modifier
                .padding(horizontal = Spacing.l)
                .background(colors.scrim.copy(alpha = NOTICE_ALPHA), containerShape(MaterialTheme.shapes.large))
                .dotOutlined()
                .padding(Spacing.m)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            if (notice.error) Icon(Icons.Outlined.BrokenImage, contentDescription = null, tint = colors.content)
            Text(notice.text, color = colors.content, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            notice.action?.let { a -> FilledTonalButton(onClick = { onAction(a) }) { Text(dotCase(a.label)) } }
        }
    }
}

@Composable
private fun CloudVideoPage(
    library: CloudLibrary,
    loader: coil3.ImageLoader,
    player: CloudPlayer,
    id: String,
    facts: ViewerFacts,
    isCurrent: Boolean,
    allow: Boolean,
    returns: Int,
    chrome: Boolean,
    lift: Dp,
    colors: ViewerColors,
    onTap: () -> Unit,
    onAllow: () -> Unit,
    onOpenBackup: () -> Unit,
    onRecheck: () -> Unit,
) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val loaded = isCurrent && player.loaded == id
    val dot = LocalUiStyle.current.isDot
    val scheme = MaterialTheme.colorScheme
    val paper = scheme.surfaceContainerHigh.toArgb()
    val ink = scheme.onSurfaceVariant.toArgb()
    val poster = remember(id, facts, paper, ink, allow, returns) {
        ImageRequest.Builder(context).data(CloudThumb(id, POSTER_PX, facts.isPrivate, true, facts.hasThumb, paper, ink, meteredOk = allow, wake = returns, phone = facts.onPhone)).build()
    }
    val aspect = when {
        loaded && player.aspect > 0f -> player.aspect
        facts.width > 0 && facts.height > 0 -> facts.width / facts.height.toFloat()
        else -> 1f
    }
    // Position is polled while playing: ExoPlayer has no position callback.
    LaunchedEffect(loaded, player.playing) {
        while (loaded && player.playing) {
            player.sync()
            delay(POSITION_POLL_MS)
        }
    }
    val notice = when {
        facts.lost -> CloudViewerModel.lostNotice(facts)
        // A video that played and stopped at a part not saved on this phone says so for that part.
        loaded && player.failed -> CloudViewerModel.videoNotice(player.failure, player.unplayable, player.phoneFailed, facts.sizeBytes, part = player.renderedId == id)
        else -> null
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(id) { detectTapGestures(onTap = { onTap() }) }
            .semantics { contentDescription = CloudViewerText.pageLabel(true, facts.takenMs) },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(aspect)) {
            if (loaded) VideoTexture(player, Modifier.fillMaxSize())
            if (!loaded || player.renderedId != id || player.failed) {
                AsyncImage(model = poster, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        if (notice != null) {
            Notice(notice, colors, onAction = { action ->
                // "Try again" over a video that could not be checked reads the bucket's list again: the player has nothing to try.
                if (CloudViewerModel.rechecks(action, facts)) {
                    onRecheck()
                } else {
                    when (action) {
                        NoticeAction.OPEN_ON_MOBILE_DATA -> onAllow()
                        NoticeAction.TRY_AGAIN -> player.retry()
                        NoticeAction.OPEN_BACKUP -> onOpenBackup()
                    }
                }
            })
        } else {
            if (loaded && player.buffering) {
                OnBlack {
                    Column(
                        Modifier
                            .background(colors.scrim.copy(alpha = NOTICE_ALPHA), containerShape(MaterialTheme.shapes.large))
                            .dotOutlined()
                            .padding(horizontal = Spacing.m, vertical = Spacing.sm),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Spacing.s),
                    ) {
                        CircularProgressIndicator(color = colors.content)
                        Text(
                            CloudViewerText.LOADING_PART,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.content,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            } else {
                AnimatedVisibility(chrome || !player.playing, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
                    IconButton(
                        onClick = player::toggle,
                        enabled = loaded,
                        modifier = Modifier
                            .size(Spacing.touchTarget + Spacing.l)
                            .background(colors.scrim.copy(alpha = PLAY_ALPHA), CircleShape)
                            .then(if (dot) Modifier.dottedBorder(androidx.compose.ui.graphics.Color.White, CircleShape) else Modifier),
                    ) {
                        Crossfade(player.playing, animationSpec = motion.effectsFast(), label = "play") { playing ->
                            Icon(
                                if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                contentDescription = if (playing) CloudViewerText.PAUSE else CloudViewerText.PLAY,
                                tint = colors.content,
                            )
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = loaded && chrome && !player.failed,
            enter = fadeIn(motion.effects()),
            exit = fadeOut(motion.effects()),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = ABOVE_TOOLBAR + lift),
        ) {
            VideoBar(player, colors)
        }
    }
}

@Composable
private fun VideoBar(player: CloudPlayer, colors: ViewerColors) {
    val duration = player.durationMs.coerceAtLeast(1L)
    val time = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    val position = (player.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    Row(
        Modifier
            .fillMaxWidth()
            .background(bottomScrim(colors))
            .padding(horizontal = Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(formatDuration(player.positionMs), style = time, color = colors.content)
        if (LocalUiStyle.current.isDot) {
            // Dot: a row of dots with one red head the finger moves, adjustable in 5 s steps with TalkBack.
            DotSeekBar(
                value = { (player.positionMs.toFloat() / duration).coerceIn(0f, 1f) },
                onValueChange = { player.seekTo((it * duration).toLong()) },
                onValueChangeFinished = {},
                description = CloudViewerText.SEEK,
                valueText = formatDuration(player.positionMs),
                step = ADJUST_STEP_MS.toFloat() / duration,
                lit = colors.content,
                rest = colors.content.copy(alpha = TRACK_ALPHA),
                head = colors.heart,
                modifier = Modifier.weight(1f).padding(horizontal = Spacing.s),
                onAdjust = { player.seekTo((it * duration).toLong()) },
            )
        } else {
            Slider(
                value = position,
                onValueChange = { player.seekTo((it * duration).toLong()) },
                colors = SliderDefaults.colors(thumbColor = colors.content, activeTrackColor = colors.content, inactiveTrackColor = colors.content.copy(alpha = TRACK_ALPHA)),
                modifier = Modifier.weight(1f).padding(horizontal = Spacing.s).semantics { contentDescription = CloudViewerText.SEEK },
            )
        }
        Text(formatDuration(player.durationMs), style = time, color = colors.content)
    }
}

@Composable
private fun VideoTexture(player: CloudPlayer, modifier: Modifier) {
    var view by remember { mutableStateOf<TextureView?>(null) }
    AndroidView(factory = { TextureView(it).also { tv -> view = tv } }, modifier = modifier)
    DisposableEffect(view, player) {
        val tv = view
        if (tv != null) player.attach(tv)
        onDispose { if (tv != null) player.detach(tv) }
    }
}

/**
 * Info (design 1 B): name, folder, date, size, pixels, when it was backed up, whether it is on this phone, and the older copies, each restorable
 * ([onRestore] null: Restore is off now, so the copies are listed without it). The viewer's, and the library tile's Info action.
 */
@Composable
internal fun CloudInfoSheet(library: CloudLibrary, id: String, onRestore: ((String) -> Unit)?, note: String? = null) {
    val entry by produceState<CloudEntry?>(null, id) { value = library.details(id) }
    val place by produceState<PhonePlace>(PhonePlace.NotChecked, id) { value = library.phonePlace(id) }
    val older by produceState(emptyList<CloudEntry>(), id) { value = library.olderCopies(id) }
    val dot = LocalUiStyle.current.isDot
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenMargin)
            .padding(bottom = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        if (dot) DotHeading(CloudViewerText.DETAILS) else Text(CloudViewerText.DETAILS, style = MaterialTheme.typography.titleLarge)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyLarge)
        val e = entry
        if (e != null) {
            val rows = CloudInfo.rows(e, place)
            rows.forEachIndexed { i, row ->
                if (dot && i > 0) DotDivider()
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(dotCase(row.label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(row.value, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (older.isNotEmpty()) {
            if (dot) DotHeading(CloudInfo.olderTitle(older.size)) else Text(CloudInfo.olderTitle(older.size), style = MaterialTheme.typography.titleMedium)
            older.forEachIndexed { i, copy ->
                if (dot && i > 0) DotDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(CloudInfo.olderRow(copy), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    if (onRestore != null) TextButton(onClick = { onRestore(copy.id) }) { Text(dotCase(CloudViewerText.RESTORE)) }
                }
            }
        }
    }
}

/** What the settled page's player follows while the screen is off: nothing changes, the player is held where it is. */
internal val HELD = Any()

/**
 * Binds the player to each of [targets] (a video's id, null for nothing, [HELD] to leave it as it is), asking the phone's own file first
 * ([onPhone], docs/CLOUD_BACKUP.md 13.9) off the main thread. A new target while that is asked drops the old one: a page covered (or swiped away)
 * during the wait is never bound, so a private video does not start for a moment behind its cover.
 */
internal suspend fun bindEach(targets: Flow<Any?>, onPhone: suspend (String) -> String?, bind: (playing: String?, phone: String?) -> Unit) =
    targets.collectLatest { target ->
        if (target !== HELD) {
            val playing = target as String?
            val phone = playing?.let { onPhone(it) }
            bind(playing, phone)
        }
    }

private val ABOVE_TOOLBAR = Spacing.barHeight + Spacing.barBottom + Spacing.sm
private const val POSTER_PX = 512
private const val CONFIRM_PX = 192
private const val POSITION_POLL_MS = 250L
private const val NOTICE_ALPHA = 0.7f
private const val PILL_ALPHA = 0.7f
private const val PLAY_ALPHA = 0.45f
private const val TRACK_ALPHA = 0.3f

/** The seek bar moves this far for one TalkBack increase or decrease. */
private const val ADJUST_STEP_MS = 5_000L

package com.markfoundry.gallery.ui.viewer

import android.content.Context
import android.os.Build
import android.text.format.DateFormat
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.RotateLeft
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.freeup.DeleteNote
import com.markfoundry.gallery.freeup.FreeUp
import com.markfoundry.gallery.ui.components.dot.OnBlack
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.viewer.cutout.CutoutScreen
import com.markfoundry.gallery.ml.cutout.PressPoint
import com.markfoundry.gallery.ml.cutout.CutoutRunner
import com.markfoundry.gallery.ui.viewer.lift.LiftActions
import com.markfoundry.gallery.ui.viewer.lift.SubjectLiftOverlay
import com.markfoundry.gallery.ui.viewer.lift.rememberSubjectLift
import com.markfoundry.gallery.ui.viewer.cutout.CutoutText
import com.markfoundry.gallery.convert.SingleEngine
import com.markfoundry.gallery.ui.viewer.convert.SingleKind
import com.markfoundry.gallery.ui.viewer.convert.SingleMenu
import com.markfoundry.gallery.ui.viewer.convert.SingleRequest
import com.markfoundry.gallery.ui.viewer.convert.SingleSheetHost
import com.markfoundry.gallery.ui.viewer.convert.SingleSheetText
import com.markfoundry.gallery.ui.viewer.convert.rememberHeicUnavailable
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.actions.BackupPlan
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.MediaFolders
import com.markfoundry.gallery.actions.RotateOutcome
import com.markfoundry.gallery.actions.RotateText
import com.markfoundry.gallery.actions.WriteResult
import com.markfoundry.gallery.backup.selected.SelectedText
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.data.MotionPhotoReader
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.ViewerSession
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BlurredCopies
import com.markfoundry.gallery.domain.CopyNote
import com.markfoundry.gallery.domain.Trash
import com.markfoundry.gallery.domain.ViewerPaging
import com.markfoundry.gallery.ml.cutout.CutoutSupport
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.LocalAlbumHub
import com.markfoundry.gallery.ui.backup.LocalBackUpSelected
import com.markfoundry.gallery.ui.map.MapFocus
import com.markfoundry.gallery.ui.privacy.BlurredViewerPage
import com.markfoundry.gallery.ui.privacy.CoveredPage
import com.markfoundry.gallery.ui.privacy.PageAction
import com.markfoundry.gallery.ui.privacy.SecureViewerPages
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.RevealWords
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.privacy.showCopyNote
import com.markfoundry.gallery.ui.privacy.rememberViewerVeil
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.dates.DateEditDialog
import com.markfoundry.gallery.ui.dates.DateEditText
import com.markfoundry.gallery.ui.onboarding.LibraryLoading
import com.markfoundry.gallery.ui.components.LocalBarClearance
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.LocalNavAnimatedVisibilityScope
import com.markfoundry.gallery.ui.components.LocalSharedMediaTarget
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ViewerToolbar
import com.markfoundry.gallery.ui.components.trashMessage
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.StripSizes
import java.time.ZoneId
import kotlin.math.max
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Full-screen viewer over the list in [session] (design 5.7 to 5.10), the route's own part of `vm.viewer` (ViewerOwner). The
 * session is a snapshot taken when the viewer opened, so every item is looked up again in the live library (or trash) by
 * id: favourites and deletes made here or elsewhere show at once, and pages that disappear are skipped.
 *
 * The viewer never navigates itself (design 10.2): [onEdit] opens the editor with the item, [onShowInFolder] the
 * item's folder (an album key, `Albums.keyOf`) and [onShowOnMap] the Map on the place of the photo's details (on top of
 * the viewer: Back returns to the photo, unless a photo opened from the Map took over the session). Without [onEdit] the
 * system editor is offered; without [onShowInFolder] the folder row only shows the path; without [onShowOnMap] the
 * location row only copies.
 */
@Composable
fun ViewerScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    @Suppress("UNUSED_PARAMETER") onSettings: ((AppSettings) -> AppSettings) -> Unit,
    actions: MediaActions,
    session: ViewerSession?,
    onClose: () -> Unit,
    onEdit: ((MediaItem) -> Unit)? = null,
    onOpenPerson: ((Long) -> Unit)? = null,
    onOpenTag: ((Long) -> Unit)? = null,
    onShowInFolder: ((String) -> Unit)? = null,
    onShowOnMap: ((MapFocus) -> Unit)? = null,
    onOpenVault: (() -> Unit)? = null, // blurfix2: the lock a covered page asks before it shows
    onShown: (Long) -> Unit = {}, // core-29: the id of the item on screen, for the route to remember across a killed process
) {
    // Built with each load off the main thread: opening a photo in a large library does not index it again.
    val liveById by vm.itemsById.collectAsStateWithLifecycle()
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val trashById = remember(trashed) { trashed.associateBy { it.id } }
    // The shell clears the session before it pops the route, and a viewer opened over this one takes it: keep drawing the
    // last one while the route animates out, so the photo has something to fly back from.
    val latch = remember { Holder<ViewerSession?>(null) }
    session?.let { latch.value = it }
    // A viewer restored after the process was killed waits here for the confirmed library (ViewerRestore): the loading look of the
    // grid, quiet for a quick read, instead of an empty screen.
    val s = session ?: latch.value ?: run {
        LibraryLoading()
        return
    }
    val items = remember(s, liveById, trashById) {
        s.items.mapNotNull { if (it.expiresSec > 0) trashById[it.id] else liveById[it.id] }
    }
    val colors = viewerColors(settings.viewerBackground)
    val close by rememberUpdatedState(onClose)

    // Restored or deleted the last item of a trash session: nothing left to show.
    LaunchedEffect(items.isEmpty()) {
        if (items.isEmpty() && session != null) {
            delay(250)
            close()
        }
    }
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().background(colors.background))
        return
    }

    ViewerContent(
        vm, s.items, s.items.getOrNull(s.index)?.id, s.restored, items, liveById, settings, colors, actions, onClose, onEdit,
        onOpenPerson = onOpenPerson, onOpenTag = onOpenTag, onShowInFolder = onShowInFolder, onShowOnMap = onShowOnMap, onOpenVault = onOpenVault, onShown = onShown,
    )
}

/** What the user did that only shows its result after the library reloads (or a system dialog is confirmed). */
private enum class Change { TRASHED, RESTORED, DELETED }

private class Pending(val item: MediaItem, val sessionIndex: Int, val change: Change)

private class Holder<T>(var value: T)

/** Which of the two vertical gestures a drag on the photo became. */
private enum class DragMode { DISMISS, SHEET }

private enum class FolderAction { COPY, MOVE }

@Composable
private fun ViewerContent(
    vm: LibraryViewModel,
    sessionItems: List<MediaItem>,
    startId: Long?,
    restored: Boolean,
    items: List<MediaItem>,
    liveById: Map<Long, MediaItem>,
    settings: AppSettings,
    colors: ViewerColors,
    actions: MediaActions,
    onClose: () -> Unit,
    onEdit: ((MediaItem) -> Unit)?,
    onOpenPerson: ((Long) -> Unit)?,
    onOpenTag: ((Long) -> Unit)?,
    onShowInFolder: ((String) -> Unit)?,
    onShowOnMap: ((MapFocus) -> Unit)?,
    onOpenVault: (() -> Unit)?,
    onShown: (Long) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHaptics.current
    val motion = LocalMotion.current
    // Dot: the chrome shows and hides in 3 alpha steps (DESIGN-DOT 7.D10); reduced motion keeps the 100 ms fade.
    val chromeFade = if (LocalUiStyle.current.isDot && !motion.reduced) motion.ratchet<Float>(CHROME_STEPS, CHROME_STEP_MS) else motion.effects()
    val density = LocalDensity.current
    val snackbars = remember { SnackbarHostState() }
    val locale = LocalConfiguration.current.locales[0]
    val is24h = DateFormat.is24HourFormat(context)
    val zone = ZoneId.systemDefault()
    val tileCorner = LocalLookTokens.current.tileCorner
    val touchExploration = rememberTouchExploration(context)
    val albums by vm.albums.collectAsStateWithLifecycle()
    val albumHub = LocalAlbumHub.current // albums3: Add to album
    val backUpSelected = LocalBackUpSelected.current
    fun say(message: String) {
        scope.launch { snackbars.showSnackbar(message, duration = SnackbarDuration.Short) }
    }
    // Details' "Copied": behind a 10 s Undo it would arrive when it no longer helps, so it is left out then.
    fun sayIfFree(message: String) {
        if (snackbars.currentSnackbarData == null) say(message)
    }

    // The photo on screen, saved with the state. The pager saves a page number, which after a killed process comes back over
    // a list built again (and so on another photo): the viewer starts on the photo, not on the number.
    val shownId = rememberSaveable { mutableLongStateOf(startId ?: Long.MIN_VALUE) }
    val startPage = remember { ViewerPaging.startPage(items.map { it.id }, shownId.longValue.takeIf { it != Long.MIN_VALUE }, startId) }
    val pager = rememberPagerState(initialPage = startPage) { items.size }
    remember(pager) { if (pager.currentPage != startPage) pager.requestScrollToPage(startPage) }

    // Keep the same photo on screen when the list changes; when the shown one goes, move to the next.
    val ids = remember(items) { items.map { it.id } }
    val seenIds = remember { Holder(ids) }
    val jumpTo = remember { Holder<Long?>(null) }
    val arriving = remember { Animatable(0f) }
    SideEffect {
        if (seenIds.value != ids) {
            val wasShown = seenIds.value.getOrNull(pager.currentPage)
            val target = jumpTo.value?.let { ids.indexOf(it) }?.takeIf { it >= 0 }
                ?: ViewerPaging.reconcile(seenIds.value, pager.currentPage, ids)
            seenIds.value = ids
            jumpTo.value = null
            if (target >= 0) pager.requestScrollToPage(target)
            // The shown photo went (trashed here or elsewhere): the next one slides in (design 5.7).
            if (wasShown != null && wasShown !in ids && !motion.reduced) scope.launch {
                arriving.snapTo(1f)
                arriving.animateTo(0f, motion.spatial())
            }
        }
    }

    val page = pager.currentPage.coerceIn(0, items.lastIndex)
    val current = items[page]
    val currentItems by rememberUpdatedState(items)
    // The preview strip (PreviewStrip.kt): follows the pager, and leads it while it is dragged. Shown for two items or more.
    val strip = if (settings.previewStrip) rememberPreviewStrip(pager) else null
    val stripSlot = strip?.takeIf { items.size > 1 }

    // The shared element: the photo on screen is the one that flies back to its tile.
    val target = LocalSharedMediaTarget.current
    val shown by rememberUpdatedState(onShown)
    LaunchedEffect(pager.settledPage, ids) {
        items.getOrNull(pager.settledPage)?.let {
            target.id = it.id
            shownId.longValue = it.id
            shown(it.id)
        }
    }

    var chrome by rememberSaveable { mutableStateOf(true) }
    val sheet = remember { InfoSheetState() }
    // A page opened from Details (a person) leaves the viewer under it; Back brings Details back at the height it had.
    var detailsBack by rememberSaveable { mutableIntStateOf(SheetMath.Detent.CLOSED.ordinal) }
    LaunchedEffect(Unit) {
        SheetMath.comeBackTo(detailsBack)?.let { at ->
            detailsBack = SheetMath.Detent.CLOSED.ordinal
            sheet.open(at)
        }
    }
    var confirmDelete by remember { mutableStateOf<MediaItem?>(null) }
    // An item Free up space moved to Trash always gets the confirm, with when its copy was checked (design 4.4).
    var confirmNote by remember { mutableStateOf<DeleteNote?>(null) }
    var noting by remember { mutableStateOf(false) }
    val freeUp = remember(context) { FreeUp.engine(context) }
    var confirmRemove by remember { mutableStateOf<MediaItem?>(null) }
    var folderPick by remember { mutableStateOf<Pair<FolderAction, MediaItem>?>(null) }
    // dates4: the item whose date is being changed (by id, so the dialog outlives a rotation and follows the library).
    var dateEditId by rememberSaveable { mutableStateOf<Long?>(null) }
    // The item whose location is being removed (owner request 12-25).
    var locationEditId by rememberSaveable { mutableStateOf<Long?>(null) }
    // cutout: the item "Cut out subject" is open for (a screen over the viewer; not kept across a restart).
    var cutoutId by remember { mutableStateOf<Long?>(null) }
    // lift: the subject the lift handed to the screen (its Edit); null from the menu entry, which cuts out every subject.
    var cutoutPick by remember { mutableStateOf<PressPoint?>(null) }
    val cutoutItem = cutoutId?.let { liveById[it] } // gone from the library: the tool is gone and so must be the hidden toolbar
    // heicsingle: "Convert to HEIC..." and "Compress..." (the photos' ids, so the sheet follows the library), and the new photo to jump to.
    var singleRequest by remember { mutableStateOf<SingleRequest?>(null) }
    var singleJump by remember { mutableStateOf<Long?>(null) }
    val heicUnavailable = rememberHeicUnavailable()
    // rotatefix: a rotate that could not keep the photo's format, waiting for a yes to a JPEG copy.
    var rotateAsk by remember { mutableStateOf<RotateAsk?>(null) }
    val autoHide = settings.tapToHideUi && !touchExploration
    val toggleChrome = { if (autoHide) chrome = !chrome }

    // Each page's zoom, so back can reset it and the chrome can hide while zoomed (design 4.4, 5.7).
    val zooms = remember { mutableStateMapOf<Long, ZoomState>() }
    val zoomed by remember { derivedStateOf { zooms[currentItems.getOrNull(pager.currentPage)?.id]?.zoomed == true } }
    // The sheet sits under the top bar (5.10): opening it brings the bar back.
    LaunchedEffect(sheet.isOpen) { if (sheet.isOpen) chrome = true }

    // The viewer route is leaving (back, or the pop after a swipe down).
    val exiting = LocalNavAnimatedVisibilityScope.current?.transition?.targetState == EnterExitState.PostExit
    val leaving = remember { Animatable(0f) }

    // Swipe down to close (7.2): the finger offset, and whether it is down or the close is under way.
    val dragOffset = remember { mutableStateOf(Offset.Zero) }
    var dismissing by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val springBack = remember { Holder<Job?>(null) }
    val height = remember { mutableFloatStateOf(1f) }
    val topChrome = remember { mutableFloatStateOf(0f) }
    val bridge = rememberDismissBridge()
    val previewing by remember { derivedStateOf { bridge.systemProgress > 0f && !sheet.isOpen && !zoomed } }
    val pose = remember {
        val drag = derivedStateOf {
            when {
                // Also while a cancelled drag springs back.
                dismissing || closing || dragOffset.value != Offset.Zero -> dragOffset.value
                bridge.systemProgress > 0f && !sheet.isOpen && !zoomed -> Offset(0f, DismissMath.backPreviewDy(bridge.systemProgress, height.floatValue))
                else -> Offset.Zero
            }
        }
        PagePose(
            drag = drag,
            height = height,
            sheet = object : State<Float> { override val value: Float get() = sheet.visible.value },
            sheetHalf = object : State<Float> { override val value: Float get() = sheet.anchors.half },
            topChrome = topChrome,
        )
    }
    val statusTop = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    val topChromePx = with(density) { (statusTop + VIEWER_TOP_BAR_HEIGHT).toPx() }
    SideEffect { topChrome.floatValue = topChromePx }
    val chromeFadePx = with(density) { DismissMath.CHROME_FADE_DP.dp.toPx() }
    val chromeAlpha = { DismissMath.chromeAlpha(pose.drag.value.y, chromeFadePx) }

    val chromeShown = (chrome || !autoHide) && !exiting
    // Inside the bottom chrome (so it hides with it and under the info sheet), and also away while zoomed or dragged
    // down. A lambda: the strip's slot reads it, so these changes do not recompose the viewer.
    val stripShown = { !zoomed && !dismissing && !closing && !previewing }
    // The status bar comes back as the viewer leaves, so the screen underneath never jumps when it reappears.
    ViewerSystemBars(visible = chromeShown || sheet.isOpen || exiting, lightIcons = colors.lightIcons && !exiting)
    KeepScreenOnEffect(settings.keepScreenOnInViewer)

    // One player for the whole viewer, playing the settled page only (and Motion Photo clips). Autoplay, mute, pausing
    // on leave and on the full sheet: VideoAutoplay.kt.
    val video = rememberViewerVideo(muted = false, settings.videoLoop)
    val autoplay = rememberVideoAutoplay(video, settings.videoAutoplayMode, touchExploration, sheetFull = sheet.detent == SheetMath.Detent.FULL)
    val motionPhotos = rememberMotionPhotos(video)
    // blurfix2: a page of a blurred folder is covered unless it is the photo the user opened (docs/PRIVATE-BLUR.md); a
    // covered page plays and probes nothing, and showing one reached by swiping asks the Vault's lock like Show does.
    // The photo the user opened is pinned once: the session's index moves when a photo is trashed (the next one takes its
    // place) and Undo opens a new session, and neither makes a page reached by swiping an "opened" one.
    // After a restore (core-29) there is no such photo: the saved pin itself is cleared (a pin from the process that was killed comes back
    // with the saved state, and a later recreation of the activity must not read it again), and a session that replaces a restored one
    // stays restored (ViewerSession.replaced).
    val pin = rememberSaveable { mutableLongStateOf(startId ?: Long.MIN_VALUE) }
    if (restored && pin.longValue != Long.MIN_VALUE) pin.longValue = Long.MIN_VALUE
    val openedId = ViewerRestore.opened(restored, pin.longValue.takeIf { it != Long.MIN_VALUE })
    val veil = rememberViewerVeil(settings.blurInViewer, openedId)
    val revealGate = rememberRevealGate(onOpenVault, ::say)
    // A photo of a blurred folder shown sharp must not be in the Recents card either, and a half-visible one during a
    // swipe must not be in a screenshot: the window is held while any page on screen is a sharp photo of a marked folder.
    SecureViewerPages(
        onScreen = {
            val shown = pager.layoutInfo.visiblePagesInfo.mapNotNull { currentItems.getOrNull(it.index) }
            shown + listOfNotNull(currentItems.getOrNull(pager.currentPage))
        },
        covered = veil::covers,
    )
    // One question for every action of the page: is it covered (ui/privacy/CoveredPage.kt)?
    val currentCovered = veil.covers(current)
    fun offers(action: PageAction) = CoveredPage.offers(action, currentCovered)
    // Cut out shows its photo sharp: when the page is covered again (the app was left), it goes with it.
    val cutoutCovered = cutoutItem?.let { veil.covers(it) } == true
    LaunchedEffect(cutoutCovered) { if (cutoutCovered) cutoutId = null }
    val settled = items.getOrNull(pager.settledPage)?.takeUnless { veil.covers(it) }
    // Live Text: the photo's text, read once it settles, never on a covered page (it would read a blurred photo's words).
    // While its overlay is open the chrome stays (it holds Copy and Share).
    val live = rememberLiveText(settled, settings.liveTextEnabled)
    // lift: press and hold on a still photo lifts its subject (ui/viewer/lift). A covered page is never read: the lift asks the veil again at every step.
    val liveNow by rememberUpdatedState(liveById)
    val lift = rememberSubjectLift(
        live = { liveNow[it] },
        covers = { veil.covers(it) },
        settled = { pager.currentPage == pager.settledPage && !pager.isScrollInProgress },
        say = ::say,
        sayCopyNote = { note -> scope.launch { snackbars.showCopyNote(note) } },
        libraryChanged = { vm.refresh() },
        onEdit = { item, press ->
            cutoutPick = press
            cutoutId = item.id
        },
    )
    // What the lift answers to: paging to another photo (by identity, not by position: a photo that leaves the list lets the next one
    // take its index), the info sheet, Live Text and the Cut out screen all put it back.
    LaunchedEffect(current.id, sheet.isOpen, live.open, cutoutId) { if (lift.active) lift.dismiss() }
    // The photos' answers are kept for the viewer's life only.
    DisposableEffect(Unit) { onDispose { CutoutRunner.cache.clear() } }
    LaunchedEffect(zoomed) { if (zoomed && autoHide && !live.open) chrome = false }
    LaunchedEffect(live.open) { if (live.open) chrome = true }
    // Paging or opening the info sheet ends the text selection.
    LaunchedEffect(current.id, sheet.isOpen) { if (sheet.isOpen || live.shownId != current.id) live.close() }
    LaunchedEffect(settled?.id) {
        motionPhotos.stop()
        autoplay.bind(settled)
        if (settled != null && !settled.isVideo) {
            motionPhotos.probe(settled)
            // Plays once per visit, never loops (5.9).
            if (settings.motionPhotoAutoplay && motionPhotos.isMotion(settled.id)) motionPhotos.play(settled, hold = false)
        }
    }
    LaunchedEffect(current.id, currentCovered) { if (!current.isVideo && !currentCovered) motionPhotos.probe(current) }
    // The details of a page that is covered (name, folder, place, people, tags) are gone with it, the sheet too.
    LaunchedEffect(currentCovered) {
        if (currentCovered) {
            sheet.close()
            sheet.visible.snapTo(0f)
        }
    }
    // Swiping to the next item stops the sound at once (5.8).
    LaunchedEffect(pager.currentPage) { if (pager.currentPage != pager.settledPage) video.pause() }

    // Trash / restore / delete forever finish when the item leaves its list (after any system dialog).
    var pending by remember { mutableStateOf<Pending?>(null) }
    var undone by remember { mutableStateOf<Pending?>(null) }
    LaunchedEffect(items) {
        val p = pending ?: return@LaunchedEffect
        if (items.none { it.id == p.item.id }) {
            pending = null
            leaving.snapTo(0f)
            when (p.change) {
                Change.TRASHED -> scope.launch {
                    // 6 s with an action (design 5.46).
                    val r = withTimeoutOrNull(SNACK_WITH_ACTION_MS) {
                        snackbars.showSnackbar(trashMessage(1), actionLabel = "Undo", duration = SnackbarDuration.Indefinite)
                    }
                    if (r == SnackbarResult.ActionPerformed) {
                        undone = p
                        actions.restore(listOf(p.item))
                    }
                }
                Change.RESTORED -> say(Trash.restoredMessage(1))
                Change.DELETED -> say(Trash.deletedMessage(1))
            }
        }
    }
    // Undo: once the photo is back in the library, put it back in the viewer and show it.
    LaunchedEffect(liveById, undone) {
        val u = undone ?: return@LaunchedEffect
        val back = liveById[u.item.id] ?: return@LaunchedEffect
        undone = null
        val base = vm.viewer.value?.items ?: sessionItems
        val list = ViewerPaging.reinsert(base, back, u.sessionIndex) { a, b -> a.id == b.id }
        jumpTo.value = back.id
        vm.replaceViewer(list, list.indexOfFirst { it.id == back.id })
    }
    // A released swipe hands the close to the navigation host; if it did not take it, close the plain way.
    val isExiting by rememberUpdatedState(exiting)
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        delay(CLOSE_FALLBACK_MS)
        if (!isExiting) onClose()
    }
    fun sessionIndexOf(item: MediaItem) = (vm.viewer.value?.items ?: sessionItems).indexOfFirst { it.id == item.id }.coerceAtLeast(0)

    fun trash(item: MediaItem) {
        lift.photoChanging(item)
        pending = Pending(item, sessionIndexOf(item), Change.TRASHED)
        // With media management the photo goes at once: it shrinks to 0.9 and fades as it leaves (5.7). Otherwise the
        // system dialog is the confirmation and the next photo slides in after it.
        if (motion.reduced || !MediaManage.isGranted(context)) {
            actions.trash(listOf(item))
            return
        }
        scope.launch {
            leaving.animateTo(1f, motion.effects())
            actions.trash(listOf(item))
            // Refused after all (a file another app owns): the photo comes back.
            delay(TRASH_SETTLE_MS)
            if (currentItems.any { it.id == item.id }) leaving.animateTo(0f, motion.spatial())
        }
    }

    fun report(result: WriteResult, done: String, verb: String, copyNote: CopyNote? = null) {
        when (result) {
            WriteResult.DONE, WriteResult.COPIED -> {
                haptics.perform(HapticFeedbackType.Confirm)
                // A copy that landed where nothing is blurred says so instead (blurfix2), with one tap to blur that folder.
                if (copyNote != null) scope.launch { snackbars.showCopyNote(copyNote) } else say(done)
                vm.refresh()
            }
            WriteResult.CANCELLED -> Unit
            WriteResult.FAILED -> {
                haptics.perform(HapticFeedbackType.Reject)
                say("Could not $verb. The file could not be changed.")
            }
        }
    }

    // rotatefix: the outcome says what happened in plain words; a JPEG copy is made only after the user says yes.
    suspend fun reportRotate(out: RotateOutcome, item: MediaItem) {
        // A write that could not be put back: whatever is on screen is stale, show the file as it is now.
        if (out.fileMayHaveChanged) {
            forgetCachedImages(context, item)
            lift.fileReplaced(item)
            vm.refresh()
        }
        if (out.result == WriteResult.FAILED) {
            haptics.perform(HapticFeedbackType.Reject)
            say(out.message)
            return
        }
        // A tap while another rotate is working says so; a refused dialog says nothing.
        if (out.result == WriteResult.CANCELLED && out.message.isNotEmpty()) {
            say(out.message)
            return
        }
        if (out.result == WriteResult.DONE) {
            forgetCachedImages(context, item)
            // A turn keeps the size (a JPEG's orientation tag, a HEIC's rotation box): the lift's stamp would not tell, the write count does.
            lift.fileReplaced(item)
        }
        // A rotated copy that landed where nothing is blurred says so instead (blurfix2).
        report(out.result, out.message, "rotate", BlurredCopies.note(item, out.copyPath, PrivateBlur.current))
    }

    // An offer (a JPEG copy, or a re-encoded HEIC copy) is asked first; anything else is told in the snackbar.
    suspend fun settleRotate(out: RotateOutcome, item: MediaItem, degrees: Int) {
        val offer = out.offer
        if (offer != null) {
            haptics.perform(HapticFeedbackType.Reject)
            rotateAsk = RotateAsk(item, degrees, offer)
        } else {
            reportRotate(out, item)
        }
    }

    fun rotate(item: MediaItem, degrees: Int) {
        lift.photoChanging(item)
        scope.launch { settleRotate(actions.rotateOutcome(item, degrees), item, degrees) }
    }

    // Back undoes the most recent thing first (4.4): the sheet, then the zoom. Closing is left to the navigation host,
    // which shows the screen underneath during a predictive back swipe.
    BackHandler(enabled = sheet.isOpen) { sheet.close() }
    BackHandler(enabled = !sheet.isOpen && zoomed) { zooms[current.id]?.reset() }
    BackHandler(enabled = live.open) { live.close() }
    BackHandler(enabled = lift.active) { lift.dismiss() }

    val doubleTap = ZoomLimits.doubleTapScale(settings.doubleTapZoomPercent)
    val swipeDown by rememberUpdatedState(settings.swipeDownToClose)
    val swipeUp by rememberUpdatedState(settings.viewerInfoOnSwipeUp && offers(PageAction.DETAILS))
    val dismissPx = with(density) { DismissMath.DISMISS_DP.dp.toPx() }
    val flingPx = with(density) { DismissMath.FLING_DP_PER_S.dp.toPx() }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { height.floatValue = it.height.toFloat().coerceAtLeast(1f) }
            .drawBehind {
                val a = DismissMath.backgroundAlpha(pose.drag.value.y, height.floatValue)
                drawRect(colors.background.copy(alpha = colors.background.alpha * a))
            },
    ) {
        HorizontalPager(
            state = pager,
            key = { items[it].id },
            beyondViewportPageCount = 1,
            pageSpacing = Spacing.m,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    verticalGestures(
                        zoomed = { zoomed },
                        sheetOpen = { sheet.isOpen },
                        downEnabled = { swipeDown },
                        upEnabled = { swipeUp },
                        onDismissStart = { at ->
                            springBack.value?.cancel()
                            dismissing = true
                            dragOffset.value = Offset.Zero
                            // The tile stays out of the match while the finger holds the photo (see DismissBridge).
                            target.id = null
                            bridge.start(at.x, at.y)
                        },
                        onDismissDrag = { delta, crossed ->
                            val next = dragOffset.value + delta
                            // Dragging up past the start does nothing: that is the info sheet's gesture (7.2).
                            dragOffset.value = Offset(next.x, max(0f, next.y))
                            if (crossed(dragOffset.value.y)) haptics.perform(HapticFeedbackType.GestureThresholdActivate)
                        },
                        dismissPx = dismissPx,
                        onDismissEnd = { velocityY ->
                            dismissing = false
                            if (DismissMath.shouldDismiss(dragOffset.value.y, velocityY, dismissPx, flingPx)) {
                                closing = true
                                target.id = currentItems.getOrNull(pager.settledPage)?.id
                                bridge.close(onClose)
                            } else {
                                bridge.cancel()
                                target.id = currentItems.getOrNull(pager.settledPage)?.id
                                springBack.value = scope.launch {
                                    animate(Offset.VectorConverter, dragOffset.value, Offset.Zero, animationSpec = motion.spatial(Offset.VisibilityThreshold)) { v, _ -> dragOffset.value = v }
                                }
                            }
                        },
                        onSheetDrag = { dyUp -> scope.launch(start = CoroutineStart.UNDISPATCHED) { sheet.dragBy(dyUp) } },
                        onSheetEnd = { velocityUp -> sheet.release(velocityUp) },
                    )
                },
        ) { index ->
            val item = items[index]
            val isCurrent = index == pager.currentPage
            val pageModifier = Modifier.graphicsLayer {
                if (index == page) {
                    val l = leaving.value
                    val a = arriving.value
                    scaleX = 1f - 0.1f * l
                    scaleY = 1f - 0.1f * l
                    alpha = (1f - l) * (1f - 0.6f * a)
                    translationX = a * size.width * 0.25f
                }
            }
            val description = ViewerText.imageDescription(item.isVideo, item.takenMs, item.dateSource, zone, locale, is24h)
            if (veil.covers(item)) {
                BlurredViewerPage(
                    item,
                    onReveal = { if (veil.needsGate(item)) revealGate.request(RevealWords.one(item.isVideo)) { veil.reveal(item.id) } else veil.reveal(item.id) },
                    modifier = pageModifier,
                ) // statsblur
            } else if (item.isVideo) {
                VideoPage(
                    item = item,
                    video = video,
                    alwaysShowControls = touchExploration,
                    description = description,
                    pose = pose,
                    dismissing = index == page,
                    tileCorner = tileCorner,
                    shared = index == pager.settledPage,
                    onTap = toggleChrome,
                    onOpenWith = { if (!ViewerIntents.openWith(context, item)) say("No app on this phone can open this") },
                    onShare = { actions.share(listOf(item), settings.stripLocationOnShare) }, // formats
                    modifier = pageModifier,
                )
            } else {
                val zoom = rememberZoomState()
                // The lift is for the current still photo only, and not while Live Text is open (its lines take the touches then).
                val liftOn = isCurrent && lift.supports(item) && !motionPhotos.mayBeMotion(item.id) && !live.open
                DisposableEffect(item.id, zoom) {
                    zooms[item.id] = zoom
                    onDispose { if (zooms[item.id] === zoom) zooms.remove(item.id) }
                }
                ZoomableImage(
                    item = item,
                    state = zoom,
                    isCurrent = isCurrent,
                    doubleTapScale = doubleTap,
                    description = if (motionPhotos.isMotion(item.id)) "$description. Motion Photo" else description,
                    pose = pose,
                    dismissing = index == page,
                    tileCorner = tileCorner,
                    shared = index == pager.settledPage,
                    // Live Text open: a tap picks a line (the overlay's), it does not hide the chrome.
                    onTap = { if (!live.open) toggleChrome() },
                    onPrevious = { scope.launch { pager.animateScrollToPage((page - 1).coerceAtLeast(0)) } },
                    onNext = { scope.launch { pager.animateScrollToPage((page + 1).coerceAtMost(items.lastIndex)) } },
                    onClose = onClose,
                    onRemoveMissing = { confirmRemove = item },
                    onHold = if (motionPhotos.isMotion(item.id)) {
                        {
                            scope.launch {
                                if (motionPhotos.play(item, hold = true)) haptics.perform(HapticFeedbackType.SegmentTick)
                            }
                        }
                    } else {
                        null
                    },
                    onHoldEnd = { if (motionPhotos.held && motionPhotos.playingId == item.id) motionPhotos.stop() },
                    modifier = pageModifier,
                    onOpenWith = { if (!ViewerIntents.openWith(context, item)) say("No app on this phone can open this") }, // formats
                    onShare = { actions.share(listOf(item), settings.stripLocationOnShare) }, // formats
                    // Motion Photos keep hold-to-play; until the probe has answered for a photo the lift stays off, so a hold is never taken from the clip.
                    onLiftSubject = if (liftOn) ({ lift.liftMain(item) }) else null,
                    overlay = {
                        MotionOverlay(item, motionPhotos, video)
                        LiveTextOverlay(item, live, zoom)
                        SubjectLiftOverlay(item, lift, zoom, enabled = liftOn)
                    },
                )
            }
        }

        // While the strip is dragged, the middle item's thumbnail stands in for the page (no full-size decodes).
        strip?.let { ScrubPreview(it, items, colors.background) }

        // Top chrome on its scrim (5.7): fades and eases down a little with taps, and fades with the dismiss drag
        // (gone after 48 dp). Reduced motion keeps the fade only (the slide snaps).
        AnimatedVisibility(
            visible = chromeShown,
            enter = fadeIn(chromeFade) + slideInVertically(motion.spatial(IntOffset.VisibilityThreshold)) { -it / CHROME_SLIDE_PARTS },
            exit = fadeOut(chromeFade) + slideOutVertically(motion.spatialFast(IntOffset.VisibilityThreshold)) { -it / CHROME_SLIDE_PARTS },
            // Design 8: TalkBack reads the top bar first, then the photo, then the toolbar (the BarHost slot is last).
            modifier = Modifier.align(Alignment.TopCenter).graphicsLayer { alpha = chromeAlpha() }.semantics { isTraversalGroup = true; traversalIndex = -1f },
        ) {
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(TOP_SCRIM_HEIGHT).background(topScrim(colors)))
                Column {
                    val trashItem = current.expiresSec > 0
                    ViewerTopBar(
                        title = ViewerText.titleDate(current.takenMs, current.dateSource, zone, locale, System.currentTimeMillis()),
                        subtitle = ViewerText.titleTime(current.takenMs, current.dateSource, zone, locale, is24h),
                        page = page,
                        itemId = current.id,
                        colors = colors,
                        favorite = null, // the heart lives in the floating toolbar pill
                        // U02: the date at the top opens Details, where the photo's own details are (not for Trash, not while it is open).
                        onTitle = if (DetailsGates.titleOpensDetails(offers(PageAction.DETAILS), trashItem, sheet.isOpen)) ({ sheet.open() }) else null,
                        menu = moreMenu(
                            item = current,
                            motionClip = motionPhotos.clipOf(current.id)?.takeIf { offers(PageAction.MOTION_COPY) },
                            covered = currentCovered,
                            onFolder = { action -> folderPick = action to current },
                            onAddToAlbum = albumHub?.let { hub -> { hub.addToAlbum(listOf(current)) } }, // albums3
                            // The page is shown (a covered one does not offer it), so nothing of it is refused as blurred.
                            onBackUp = backUpSelected?.let { backUp -> { backUp(listOf(current), covered = { false }) } },
                            onSetAs = { if (!ViewerIntents.setAs(context, current)) say("No app on this phone can use this") },
                            onOpenWith = { if (!ViewerIntents.openWith(context, current)) say("No app on this phone can open this") },
                            onPrint = { if (!ViewerPrint.print(context, current)) say("Could not print. Printing is not available on this phone.") },
                            onRotate = { degrees -> rotate(current, degrees) },
                            onSaveClip = { clip ->
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) { MotionFiles.saveClip(context, current, clip) }
                                    report(if (saved != null) WriteResult.DONE else WriteResult.FAILED, "Saved the video as a copy", "save the video", BlurredCopies.note(current, saved?.path, PrivateBlur.current))
                                }
                            },
                            onSaveStill = { clip ->
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) { MotionFiles.saveStill(context, current, clip) }
                                    report(if (saved != null) WriteResult.DONE else WriteResult.FAILED, "Saved the still as a copy", "save the still", BlurredCopies.note(current, saved?.path, PrivateBlur.current))
                                }
                            },
                            onCutOut = if (offers(PageAction.CUT_OUT) && CutoutSupport.canCutOut(current.mime, current.name, current.isVideo, current.expiresSec > 0, Build.VERSION.SDK_INT)) ({ cutoutPick = null; cutoutId = current.id }) else null, // cutout
                            onConvert = if (offers(PageAction.CONVERT) && SingleMenu.canConvert(current) && !heicUnavailable) ({ singleRequest = SingleRequest(SingleKind.CONVERT, listOf(current.id)) }) else null, // heicsingle
                            onCompress = if (offers(PageAction.COMPRESS) && SingleMenu.canCompress(current)) ({ singleRequest = SingleRequest(SingleKind.COMPRESS, listOf(current.id)) }) else null, // heicsingle
                        ).map { e -> e.copy(onClick = { if (PageActions.steady(strip, pager)) e.onClick() }) },
                        onBack = onClose,
                        onFavorite = { actions.setFavorite(listOf(current), !current.favorite) },
                    )
                    ChipRow {
                        // The chip pops in once the file is known to be a Motion Photo (the probe is async).
                        AnimatedVisibility(
                            visible = motionPhotos.isMotion(current.id) && offers(PageAction.MOTION_CHIP),
                            enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = CHIP_POP_SCALE),
                            exit = fadeOut(motion.effectsFast()),
                        ) {
                            val playing = motionPhotos.playingId == current.id
                            val progress = if (playing && video.durationMs > 0) video.positionMs.toFloat() / video.durationMs else 0f
                            MotionChip(playing, progress, onPlay = {
                                if (playing) motionPhotos.stop() else scope.launch { motionPhotos.play(current, hold = false) }
                            })
                        }
                        AnimatedVisibility(
                            visible = live.found(current.id),
                            enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = CHIP_POP_SCALE),
                            exit = fadeOut(motion.effectsFast()),
                        ) {
                            LiveTextChip(live.open, live.selected.size, onClick = { live.toggleOpen() })
                        }
                        // No model files yet: offer them (a chip, never a sheet by itself).
                        AnimatedVisibility(
                            visible = settings.liveTextEnabled && live.offering && LiveTextPick.readable(current),
                            enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = CHIP_POP_SCALE),
                            exit = fadeOut(motion.effectsFast()),
                        ) {
                            LiveTextOfferChip(onClick = live.askModel)
                        }
                        if (trashItem) DaysLeftPill(current.expiresSec)
                    }
                }
            }
        }

        // Bottom: scrim, then the video's seek and control rows above the toolbar (5.8).
        AnimatedVisibility(
            visible = chromeShown && !sheet.isOpen,
            enter = fadeIn(chromeFade),
            exit = fadeOut(chromeFade),
            modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = chromeAlpha() },
        ) {
            val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = BOTTOM_SCRIM_HEIGHT + inset)
                    .background(bottomScrim(colors)),
                verticalArrangement = Arrangement.Bottom,
            ) {
                AnimatedVisibility(
                    visible = current.isVideo && video.loadedId == current.id && !video.failed,
                    enter = fadeIn(motion.effects()) + expandVertically(motion.spatial(IntSize.VisibilityThreshold), Alignment.Top),
                    exit = fadeOut(motion.effectsFast()) + shrinkVertically(motion.spatialFast(IntSize.VisibilityThreshold), Alignment.Top),
                ) { VideoControls(video, colors, Modifier.videoControlsBacking(colors)) }
                stripSlot?.let { PreviewStripSlot(it, stripShown, items, colors) }
                // Room for the toolbar in the shell's bottom slot.
                Spacer(Modifier.height(inset + Spacing.barHeight + Spacing.barBottom + Spacing.xs))
            }
        }

        if (sheet.isOpen && offers(PageAction.DETAILS)) {
            // Collected only while Info is open: when this file was backed up as it is now, or that it is not yet.
            val backupMarks by vm.backupMarks.collectAsStateWithLifecycle()
            InfoSheet(
                backupLine = com.markfoundry.gallery.ui.cloudgrid.CloudGridText.backupInfo(backupMarks, current),
                state = sheet,
                item = current,
                viewerHeightPx = height.floatValue,
                topChromePx = topChromePx,
                onSetAs = { if (!ViewerIntents.setAs(context, current)) say("No app on this phone can use this") },
                onPrint = if (current.isVideo) null else ({ if (!ViewerPrint.print(context, current)) say("Could not print. Printing is not available on this phone.") }),
                onCopyTo = { folderPick = FolderAction.COPY to current },
                onMoveToVault = { lift.photoChanging(current); actions.moveToVault(listOf(current)) }, // vault3
                onAddToAlbum = albumHub?.let { hub -> { hub.addToAlbum(listOf(current)) } }, // albums3
                onShowInFolder = onShowInFolder?.let { open -> { open(Albums.keyOf(current)) } },
                // Like Remove, not for an item in the trash (the map has none); offer() still refuses it.
                onShowOnMap = onShowOnMap?.takeIf { current.expiresSec <= 0 }?.let { open ->
                    { lat, lon ->
                        // The map leaves hidden albums, blurred folders and Trash off: the row says so instead of going there.
                        val hidden = OrganizeStores.albumPrefs(context).flow.value.hidden
                        when (val offer = MapFocus.offer(current, lat, lon, hidden, PrivateBlur.current)) {
                            is MapFocus.Offer.Open -> {
                                sheet.close()
                                open(offer.at)
                            }
                            is MapFocus.Offer.Refused -> say(offer.say)
                        }
                    }
                },
                onMessage = ::sayIfFree,
                modifier = Modifier.align(Alignment.BottomCenter),
                // U07, U08: a person or a tag opens a page over the viewer (not for an item in the trash, where tags keep their old tap).
                onOpenPerson = if (!DetailsGates.personPageOpens(current.expiresSec > 0)) null else onOpenPerson?.let { open ->
                    { id ->
                        detailsBack = sheet.detent.ordinal
                        open(id)
                    }
                },
                onOpenTag = if (current.expiresSec > 0) null else onOpenTag?.let { open ->
                    { id ->
                        detailsBack = sheet.detent.ordinal
                        open(id)
                    }
                },
                onTagRemoved = { message, undo ->
                    scope.launch {
                        snackbars.currentSnackbarData?.dismiss()
                        val r = snackbars.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Long)
                        if (r == SnackbarResult.ActionPerformed) undo()
                    }
                },
                // dates4: not for an item in the trash.
                onEditDate = if (!DetailsGates.dateEditable(current.expiresSec > 0)) null else ({ dateEditId = current.id }),
                onRemoveLocation = if (current.expiresSec > 0) null else ({ locationEditId = current.id }),
            )
        }

        val clearance = LocalBarClearance.current
        val toolbarUp = chromeShown && !sheet.isOpen && !dismissing && !closing && !previewing
        // The inverted snackbar is black in the light Dot theme, which would vanish on the black viewer: it gets the dark scheme.
        OnBlack {
            SnackbarHost(
                snackbars,
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = Spacing.s)
                    // Never negative, whatever the clearance.
                    .padding(bottom = if (toolbarUp) (clearance + Spacing.sm - Spacing.m).coerceAtLeast(0.dp) else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + Spacing.sm)
                    // Above the preview strip's room.
                    .padding(bottom = if (toolbarUp && stripSlot != null) StripSizes.strip else 0.dp),
            )
        }

        // lift: Copy, Share, Save and Edit for the lifted subject, placed from its box through the photo's zoom and pan.
        val navBottomPx = with(density) { WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().toPx() }
        LiftActions(
            lift,
            current.id,
            zooms[current.id],
            topInsetPx = { if (chromeShown) topChrome.floatValue else 0f },
            bottomInsetPx = { if (toolbarUp) with(density) { (clearance + (if (stripSlot != null) StripSizes.strip else 0.dp)).toPx() } else navBottomPx },
        )

        // cutout: "Cut out subject" is a screen over the whole viewer (it follows the item by id, like the dialogs).
        cutoutItem?.let { item ->
            CutoutScreen(item, settings, onClose = { cutoutId = null }, onLibraryChanged = { vm.refresh() }, pick = cutoutPick)
        }
    }

    // The bottom actions live in the shell's one bottom slot (design 6.2): the viewer toolbar, or Restore and Delete
    // permanently for an item in the trash.
    val toolbarVisible = chromeShown && !sheet.isOpen && !dismissing && !closing && !previewing && cutoutItem == null
    BarToolbar(VIEWER_TOOLBAR_KEY, visible = toolbarVisible) {
        val item = current
        val toolbarActions = if (item.expiresSec > 0) {
            listOf(
                ToolbarAction("Restore", Icons.Outlined.RestoreFromTrash, {
                    pending = Pending(item, sessionIndexOf(item), Change.RESTORED)
                    actions.restore(listOf(item))
                }),
                ToolbarAction("Delete permanently", Icons.Outlined.DeleteForever, {
                    if (!noting) {
                        noting = true
                        scope.launch {
                            val note = try {
                                DeleteNote.of(freeUp, listOf(item.id))
                            } finally {
                                noting = false
                            }
                            if (DeleteNote.ask(note, settings.confirmPermanentDelete)) {
                                val looks = DeleteNote.looks(note)
                                confirmNote = note.copy(looking = looks)
                                confirmDelete = item
                                // The drive's listing fills the line in later: the confirm never waits for a sleeping drive.
                                if (looks) {
                                    val looked = DeleteNote.of(freeUp, listOf(item.id), look = true)
                                    if (confirmDelete === item) confirmNote = DeleteNote.after(note, looked)
                                }
                            } else {
                                pending = Pending(item, sessionIndexOf(item), Change.DELETED)
                                // Only while it is still in the Trash: restored meanwhile, it is a live photo.
                                actions.deletePermanently(listOf(item), onlyStillTrashed = true)
                            }
                        }
                    }
                }, destructive = true),
            )
        } else {
            listOfNotNull(
                if (CoveredPage.offers(PageAction.SHARE, currentCovered)) {
                    ToolbarAction("Share", Icons.Outlined.Share, { actions.share(listOf(item), settings.stripLocationOnShare) })
                } else {
                    null
                },
                ToolbarAction(
                    if (item.favorite) "Remove from Favourites" else "Add to Favourites",
                    if (item.favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    { actions.setFavorite(listOf(item), !item.favorite) },
                    signal = item.favorite,
                ),
                // The editor is for photos only (review P2): no Edit on a video.
                if (item.isVideo || !CoveredPage.offers(PageAction.EDIT, currentCovered)) {
                    null
                } else {
                    ToolbarAction("Edit", Icons.Outlined.Tune, {
                        if (onEdit != null) onEdit(item) else if (!ViewerIntents.edit(context, item)) say("No app on this phone can edit this")
                    })
                },
                if (CoveredPage.offers(PageAction.DETAILS, currentCovered)) {
                    ToolbarAction("Details", Icons.Outlined.Info, { if (sheet.isOpen) sheet.close() else sheet.open() })
                } else {
                    null
                },
                // vault3: Move to Vault hands the item to the vault, which opens to finish it.
                ToolbarAction("Move to Vault", Icons.Outlined.Lock, { lift.photoChanging(item); actions.moveToVault(listOf(item)) }),
                ToolbarAction("Move to Trash", Icons.Outlined.DeleteOutline, { trash(item) }),
            )
        }
        ViewerToolbar(
            // Off while the strip shows another picture than the page (PageActions).
            PageActions.guard(if (live.open && live.found(item.id)) liveTextActions(live, context, ::say) else toolbarActions) { PageActions.steady(strip, pager) },
            onBlack = colors.toolbarOnBlack,
        )
    }

    confirmDelete?.let { item ->
        DeletePermanentlyDialog(
            isVideo = item.isVideo,
            onConfirm = {
                confirmDelete = null
                haptics.perform(HapticFeedbackType.Confirm)
                pending = Pending(item, sessionIndexOf(item), Change.DELETED)
                actions.deletePermanently(listOf(item), onlyStillTrashed = true)
            },
            onDismiss = { confirmDelete = null },
            freedUp = confirmNote?.line(ofOne = true),
        )
    }

    confirmRemove?.let { item ->
        RemoveMissingDialog(
            isVideo = item.isVideo,
            onConfirm = {
                confirmRemove = null
                scope.launch {
                    // Checked again: a card put back since the photo failed to open means the file is there.
                    val missing = withContext(Dispatchers.IO) { MissingFile.isMissing(MediaAccess.current(context)) { context.contentResolver.openFileDescriptor(item.uri, "r")?.close() } }
                    if (missing) {
                        pending = Pending(item, sessionIndexOf(item), Change.DELETED)
                        actions.deletePermanently(listOf(item))
                    } else {
                        say(MissingFile.CAME_BACK)
                    }
                }
            },
            onDismiss = { confirmRemove = null },
        )
    }

    dateEditId?.let { id -> liveById[id] }?.let { item ->
        DateEditDialog(
            listOf(item),
            preferred = settings.saveEditMode,
            writes = actions.originals,
            onDismiss = { dateEditId = null },
            onDone = { result ->
                dateEditId = null
                scope.launch {
                    snackbars.currentSnackbarData?.dismiss()
                    val undo = result.undo
                    val r = snackbars.showSnackbar(
                        result.message,
                        actionLabel = undo?.let { DateEditText.UNDO },
                        duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
                    )
                    if (r == SnackbarResult.ActionPerformed) undo?.invoke()
                }
            },
        )
    }

    locationEditId?.let { id -> liveById[id] }?.let { item ->
        // Off the main thread: what the removal does about an earlier edit's backup is said in the dialog (Undo takes the edit back too, or
        // there is no Undo for this step), settled the way the write itself will settle it.
        val plan by produceState(BackupPlan.UNKNOWN, item.id) { value = actions.originals.backupFor(item) }
        RemoveLocationDialog(
            preferred = settings.saveEditMode,
            plan = plan,
            onDismiss = { locationEditId = null },
            onPick = { mode ->
                locationEditId = null
                scope.launch { removeLocationAndSay(item, mode, actions.originals, snackbars) }
            },
        )
    }

    // heicsingle: the sheet, and the jump to the photo a run made (once the library shows it, next to the one that was open).
    singleRequest?.let { r ->
        SingleSheetHost(r, r.ids.mapNotNull { liveById[it] }, settings, actions, onClose = { singleRequest = null })
    }
    LaunchedEffect(Unit) {
        SingleEngine.get(context).events.collect { e -> if (e is SingleEngine.Event.Finished && e.newIds.isNotEmpty()) singleJump = e.newIds.first() }
    }
    LaunchedEffect(liveById, singleJump) {
        val id = singleJump ?: return@LaunchedEffect
        val made = liveById[id] ?: return@LaunchedEffect
        singleJump = null
        val base = vm.viewer.value?.items ?: sessionItems
        val list = ViewerPaging.reinsert(base, made, sessionIndexOf(currentItems.getOrNull(pager.currentPage) ?: made) + 1) { a, b -> a.id == b.id }
        jumpTo.value = made.id
        vm.replaceViewer(list, list.indexOfFirst { it.id == made.id })
    }
    LaunchedEffect(singleJump) {
        if (singleJump != null) {
            delay(SINGLE_JUMP_WAIT_MS)
            singleJump = null
        }
    }

    rotateAsk?.let { ask ->
        RotateOfferDialog(
            ask,
            onConfirm = {
                rotateAsk = null
                scope.launch {
                    val out = when (ask.offer.kind) {
                        RotateText.OfferKind.JPEG_COPY -> actions.rotateAsJpegCopy(ask.item, ask.degrees)
                        RotateText.OfferKind.HEIC_COPY -> actions.rotateAsHeicCopy(ask.item, ask.degrees)
                    }
                    settleRotate(out, ask.item, ask.degrees)
                }
            },
            onDismiss = { rotateAsk = null },
        )
    }

    folderPick?.let { (action, item) ->
        FolderPickerSheet(
            title = if (action == FolderAction.COPY) "Copy to folder" else "Move to folder",
            albums = albums.filter { MediaFolders.takes(it.path, move = action == FolderAction.MOVE) }, // albums3
            currentKey = Albums.keyOf(item),
            onPick = { album: Album ->
                folderPick = null
                // A move can put the photo in a blurred folder: the lift and what the model kept of it go before the write, not when the library catches up.
                if (action == FolderAction.MOVE) lift.photoChanging(item)
                scope.launch {
                    val r = if (action == FolderAction.COPY) actions.copyTo(item, album.path) else actions.moveTo(item, album.path)
                    if (action == FolderAction.COPY) report(r, "Copied to ${album.name}", "copy") else report(r, "Moved to ${album.name}", "move")
                }
            },
            onDismiss = { folderPick = null },
        )
    }
}

/** The More menu of design 5.7; Motion Photos add "Save video as a copy" and "Save still as a copy" (5.9). */
private fun moreMenu(
    item: MediaItem,
    motionClip: MotionPhotoReader.Embedded?,
    onFolder: (FolderAction) -> Unit,
    onAddToAlbum: (() -> Unit)?,
    onSetAs: () -> Unit,
    onOpenWith: () -> Unit,
    onPrint: () -> Unit,
    onRotate: (Int) -> Unit,
    onSaveClip: (MotionPhotoReader.Embedded) -> Unit,
    onSaveStill: (MotionPhotoReader.Embedded) -> Unit,
    onCutOut: (() -> Unit)? = null, // cutout
    covered: Boolean = false, // blurfix2: a covered page offers only what never draws the photo
    onConvert: (() -> Unit)? = null, // heicsingle
    onCompress: (() -> Unit)? = null, // heicsingle
    onBackUp: (() -> Unit)? = null,
): List<MenuEntry> {
    if (item.expiresSec > 0) {
        return if (CoveredPage.offers(PageAction.OPEN_WITH, covered)) listOf(MenuEntry("Open with...", Icons.AutoMirrored.Outlined.OpenInNew, onClick = onOpenWith)) else emptyList()
    }
    return buildList {
        // albums3: the picker of the user's own albums (photos from anywhere, nothing moved).
        add(MenuEntry("Add to album", Icons.Outlined.PhotoAlbum, enabled = onAddToAlbum != null) { onAddToAlbum?.invoke() })
        // Backs up this one item, the phone's copy kept; only an item of the library on a page that is shown (docs/BACKUP_SELECTED.md).
        if (onBackUp != null && item.id >= 0 && item.source == null && CoveredPage.offers(PageAction.BACK_UP, covered)) add(MenuEntry(SelectedText.MENU, Icons.Outlined.Backup, onClick = onBackUp))
        if (CoveredPage.offers(PageAction.COPY_OR_MOVE, covered)) {
            add(MenuEntry("Move to folder...", Icons.Outlined.DriveFileMove) { onFolder(FolderAction.MOVE) })
            add(MenuEntry("Copy to folder...", Icons.Outlined.ContentCopy) { onFolder(FolderAction.COPY) })
        }
        if (!item.isVideo && CoveredPage.offers(PageAction.SET_AS, covered)) add(MenuEntry("Set as...", Icons.Outlined.Wallpaper, onClick = onSetAs))
        if (CoveredPage.offers(PageAction.OPEN_WITH, covered)) add(MenuEntry("Open with...", Icons.AutoMirrored.Outlined.OpenInNew, onClick = onOpenWith))
        if (!item.isVideo) {
            if (CoveredPage.offers(PageAction.PRINT, covered)) add(MenuEntry("Print", Icons.Outlined.Print, onClick = onPrint))
            if (CoveredPage.offers(PageAction.ROTATE, covered)) {
                add(MenuEntry("Rotate left", Icons.AutoMirrored.Outlined.RotateLeft) { onRotate(-90) })
                add(MenuEntry("Rotate right", Icons.AutoMirrored.Outlined.RotateRight) { onRotate(90) })
            }
        }
        if (motionClip != null) {
            add(MenuEntry("Save video as a copy", Icons.Outlined.Movie) { onSaveClip(motionClip) })
            add(MenuEntry("Save still as a copy", Icons.Outlined.Image) { onSaveStill(motionClip) })
        }
        if (onCutOut != null) add(MenuEntry(CutoutText.MENU, Icons.Outlined.ContentCut, onClick = onCutOut)) // cutout
        if (onConvert != null) add(MenuEntry(SingleSheetText.CONVERT_MENU, Icons.Outlined.SwapHoriz, onClick = onConvert)) // heicsingle
        if (onCompress != null) add(MenuEntry(SingleSheetText.COMPRESS_MENU, Icons.Outlined.Compress, onClick = onCompress)) // heicsingle
    }
}

/** "{n} days left" for an item opened from the Trash (5.7); 1 to 3 days use the error container (2.9). */
@Composable
private fun DaysLeftPill(expiresSec: Long) {
    val now = System.currentTimeMillis()
    val cs = MaterialTheme.colorScheme
    val urgent = ViewerText.daysLeftCount(expiresSec, now) <= 3
    OverlayChip(
        text = ViewerText.daysLeft(expiresSec, now),
        icon = Icons.Outlined.Schedule,
        container = if (urgent) cs.errorContainer else Color.Black.copy(alpha = 0.55f),
        content = if (urgent) cs.onErrorContainer else Color.White,
    )
}

/**
 * The two vertical drags on a photo at fit (design 7.2 and 5.10). A drag steeper than 60 degrees past touch slop
 * becomes either a dismiss (down, when allowed and the sheet is closed) or a sheet drag (up, or any drag while the
 * sheet is open). Anything else (a page swipe, a pinch, a pan of a zoomed photo) is left alone.
 */
private suspend fun PointerInputScope.verticalGestures(
    zoomed: () -> Boolean,
    sheetOpen: () -> Boolean,
    downEnabled: () -> Boolean,
    upEnabled: () -> Boolean,
    onDismissStart: (Offset) -> Unit,
    onDismissDrag: (Offset, crossed: (Float) -> Boolean) -> Unit,
    dismissPx: Float,
    onDismissEnd: (Float) -> Unit,
    onSheetDrag: (Float) -> Unit,
    onSheetEnd: (Float) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (zoomed()) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop
        var total = Offset.Zero
        var mode: DragMode? = null
        var lead: PointerInputChange = down
        while (mode == null) {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
            val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed) return@awaitEachGesture
            total += change.positionChange()
            if (total.getDistance() > slop) {
                if (!DismissMath.isSteep(total.x, total.y)) return@awaitEachGesture
                mode = when {
                    sheetOpen() -> DragMode.SHEET
                    total.y > 0f && downEnabled() -> DragMode.DISMISS
                    total.y < 0f && upEnabled() -> DragMode.SHEET
                    else -> return@awaitEachGesture
                }
                change.consume()
                lead = change
            }
        }
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(lead)
        var crossedOnce = false
        val crossed = { dy: Float ->
            val now = !crossedOnce && DismissMath.pastThreshold(dy, dismissPx)
            if (now) crossedOnce = true
            now
        }
        if (mode == DragMode.DISMISS) {
            onDismissStart(down.position)
            onDismissDrag(total, crossed)
        } else {
            onSheetDrag(-total.y)
        }
        drag(lead.id) { change ->
            tracker.addPointerInputChange(change)
            val delta = change.positionChange()
            if (mode == DragMode.DISMISS) onDismissDrag(delta, crossed) else onSheetDrag(-delta.y)
            change.consume()
        }
        val vy = tracker.calculateVelocity().y
        if (mode == DragMode.DISMISS) onDismissEnd(vy) else onSheetEnd(-vy)
    }
}

@Composable
private fun KeepScreenOnEffect(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** TalkBack or another touch-exploration service: then the chrome never hides by itself (design 5.7 and 8). */
@Composable
private fun rememberTouchExploration(context: Context): Boolean {
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    LifecycleResumeEffect(manager) {
        on = manager?.isTouchExplorationEnabled == true
        onPauseOrDispose {}
    }
    return on
}

private const val VIEWER_TOOLBAR_KEY = "viewer"
private const val SNACK_WITH_ACTION_MS = 6_000L
private const val TRASH_SETTLE_MS = 1_500L
private const val CLOSE_FALLBACK_MS = 800L
/** heicsingle: how long the viewer waits for a new photo to show in the library before it stops looking for it. */
private const val SINGLE_JUMP_WAIT_MS = 15_000L
/** The top chrome eases in from a quarter of its height above. */
private const val CHROME_SLIDE_PARTS = 4
private const val CHIP_POP_SCALE = 0.9f

private const val CHROME_STEPS = 3
private const val CHROME_STEP_MS = 90

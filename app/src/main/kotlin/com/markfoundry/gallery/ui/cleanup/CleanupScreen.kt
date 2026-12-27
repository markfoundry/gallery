package com.markfoundry.gallery.ui.cleanup

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.CleanupEngine
import com.markfoundry.gallery.data.CleanupReport
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.theme.LocalMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cleanup (design 5.34 to 5.36). Entry point: `CleanupScreen(vm, actions, onBack)`; the rest is optional.
 * - [vm]: the shared library. The analysis runs on its items (hidden folders left out) in the process-wide
 *   [CleanupEngine], so it goes on and its result stays when the screen is left and reopened.
 * - [actions]: every removal goes through [MediaActions.trash] (restorable from Trash for 30 days); nothing here
 *   deletes permanently.
 * - [settings]: for the review grids (pinch, scroller); without it the defaults apply.
 * - [startKind]: open straight on one review (`cleanup/screenshots`, see [CleanupKind.fromRoute]); Back then leaves.
 * - [onOpen]: the shell's viewer, used to play a video from the compare view; without it videos show their poster.
 *
 * The overview and the five reviews are one screen with its own small back stack (saved across rotation): Back
 * clears a selection first, then closes the compare view, then returns to the overview, then leaves.
 */
@Composable
fun CleanupScreen(
    vm: LibraryViewModel,
    actions: MediaActions,
    onBack: () -> Unit,
    settings: AppSettings = AppSettings(),
    startKind: CleanupKind? = null,
    onOpen: ((List<MediaItem>, Int) -> Unit)? = null,
    // freeup: opens "Free up space" from its card on the overview; without it the card is not shown.
    onOpenFreeUp: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val engine = remember { CleanupEngine.get(context) }
    val state by engine.state.collectAsStateWithLifecycle()
    val ignored by engine.ignored.collectAsStateWithLifecycle()
    // index3: Cleanup forgets hashes of photos that are gone, so it waits for a read checked against MediaStore.
    val items by vm.confirmedItems.collectAsStateWithLifecycle()
    LaunchedEffect(items) { items?.let { engine.start(it) } }
    val report = rememberLiveReport(state.report, items, ignored)
    var openName by rememberSaveable { mutableStateOf(startKind?.name) }
    val open = openName?.let { name -> CleanupKind.entries.firstOrNull { it.name == name } }
    val leave = startKind != null
    // heicconv: "Save space: JPG to HEIC", opened from its card on the overview.
    var heicOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = heicOpen) { heicOpen = false }
    BackHandler(enabled = open != null && !leave && !heicOpen) { openName = null }
    fun back() {
        if (open != null && !leave) openName = null else onBack()
    }
    val library = { items }
    val play = onOpen?.let { o -> { item: MediaItem -> o(listOf(item), 0) } }
    val motion = LocalMotion.current

    AnimatedContent(
        targetState = if (heicOpen) HeicTarget else open,
        transitionSpec = {
            // Into a review: fades in growing slightly; back out: the review shrinks towards 0.9 (as pushed screens do, 4.4).
            when {
                motion.reduced -> fadeIn(motion.effects()) togetherWith fadeOut(motion.effects())
                targetState != null -> fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = ENTER_FROM) togetherWith fadeOut(motion.effectsFast())
                else -> fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) + scaleOut(motion.spatial(), targetScale = LEAVE_TO)
            }
        },
        modifier = Modifier.fillMaxSize(),
        label = "cleanup",
    ) { target ->
        if (target === HeicTarget) {
            HeicConvertScreen(items, onBack = { heicOpen = false })
            return@AnimatedContent
        }
        when (val kind = target as CleanupKind?) {
            null -> CleanupOverviewScreen(
                report = report,
                rows = remember(report, state.progress) { CleanupOverview.rows(report, state.progress) },
                running = state.running,
                error = state.error != null,
                onOpen = { openName = it.name },
                onRetry = { items?.let { engine.start(it, force = true) } },
                onBack = onBack,
                tools = { HeicToolCard(items, onOpen = { heicOpen = true }) },
                onOpenFreeUp = onOpenFreeUp,
            )
            CleanupKind.DUPLICATES, CleanupKind.SIMILAR -> SetReviewScreen(
                kind = kind,
                sets = remember(report, kind) { report?.takeIf { kind in it.ready }?.let { setsOf(kind, it) } },
                actions = actions,
                library = library,
                onIgnore = engine::setIgnored,
                onPlay = play,
                onBack = ::back,
            )
            else -> ReviewListScreen(kind, report, settings, actions, library, play, ::back)
        }
    }
}

/** heicconv: the converter's place in this screen's back stack, next to the five reviews. */
private object HeicTarget

private const val ENTER_FROM = 0.96f
private const val LEAVE_TO = 0.9f

private fun setsOf(kind: CleanupKind, report: CleanupReport): List<ReviewSet> =
    if (kind == CleanupKind.DUPLICATES) report.duplicates.map(ReviewSet::of) else report.similar.map(ReviewSet::of)

/**
 * The engine's report as the library is now ([CleanupReport.live]): what was trashed here or elsewhere leaves at once
 * and comes back with Undo, before the next analysis. The first value is worked out at once (so a reopened screen
 * shows its result in the first frame); later ones off the main thread, the previous value showing meanwhile.
 */
@Composable
private fun rememberLiveReport(report: CleanupReport?, items: List<MediaItem>?, ignored: Set<String>): CleanupReport? {
    var live by remember { mutableStateOf(if (report == null || items == null) report else report.live(items.associateBy { it.id }, ignored)) }
    LaunchedEffect(report, items, ignored) {
        live = if (report == null || items == null) report else withContext(Dispatchers.Default) { report.live(items.associateBy { it.id }, ignored) }
    }
    return live
}

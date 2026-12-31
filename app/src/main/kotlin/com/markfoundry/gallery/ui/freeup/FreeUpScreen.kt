package com.markfoundry.gallery.ui.freeup

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.FreeUpWorker
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.rememberScanCondition
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.backup.rememberStartBackup
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.tabular
import kotlinx.coroutines.delay

/** What the screens can open besides themselves. The shell fills them in; a harness fills them with nothing. */
class FreeUpNav(
    val openTrash: () -> Unit = {},
    val openBackup: () -> Unit = {},
    val openVault: () -> Unit = {},
    val openFreed: () -> Unit = {},
    val openDrives: () -> Unit = {},
    val startBackup: () -> Unit = {},
    val openLocationSettings: () -> Unit = {},
    val allowLocation: () -> Unit = {},
    val allowMediaManagement: () -> Unit = {},
)

/** How often the page reads the engine again while it only waits for something else (a backup to finish). */
private const val WAIT_REFRESH_MS = 3_000L

/**
 * Settings > Cleanup > Free up space (route `freeup`): the shell's entry. It hands the activity's [FreeUpHost] the shell's media
 * actions (the Trash requests go through them and nothing else) and the folders the backup takes, and opens the other screens.
 */
@Composable
fun FreeUpEntry(
    vm: LibraryViewModel,
    actions: MediaActions,
    onBack: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenVault: () -> Unit,
    onOpenFreed: () -> Unit,
    onOpenDrives: () -> Unit,
    engine: FreeUpEngine? = null,
) {
    val context = LocalContext.current
    val host = rememberFreeUpHost(actions, engine)
    val folders = rememberBackedUpFolders(vm)
    LaunchedEffect(folders) { host.controller.setFolderList(folders) }
    val startBackup = rememberStartBackup()
    // Photo locations are asked for here, where the need shows: Android's own dialog, then the screen asks the engine again.
    val allowLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> host.controller.locationAnswered(granted) }
    val nav = remember(context, startBackup, allowLocation, onOpenTrash, onOpenBackup, onOpenVault, onOpenFreed, onOpenDrives) {
        FreeUpNav(
            openTrash = onOpenTrash,
            openBackup = onOpenBackup,
            openVault = onOpenVault,
            openFreed = onOpenFreed,
            openDrives = onOpenDrives,
            startBackup = {
                startBackup()
                host.controller.refresh()
            },
            openLocationSettings = { context.tryStart(MediaManage.appDetailsIntent(context)) },
            allowLocation = { allowLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) },
            allowMediaManagement = { if (!context.tryStart(MediaManage.settingsIntent(context))) context.tryStart(MediaManage.appDetailsIntent(context)) },
        )
    }
    FreeUpScreen(host.controller, nav, onBack)
}

private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

/**
 * The flow of design 2.3 on one screen: Choose, Checking, Ready, Moving and the Result are the same page showing what the engine says
 * now ([FreeUpPages]). Leaving it, turning it, killing it or tapping twice cannot make it say anything the journal does not.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreeUpScreen(controller: FreeUpController, nav: FreeUpNav, onBack: () -> Unit, showNoMatches: Boolean = false) {
    val ui by controller.ui.collectAsStateWithLifecycle()
    val page = remember(ui) { FreeUpPages.of(ui) }
    var folderSheet by rememberSaveable { mutableStateOf(false) }
    var noMatchSheet by rememberSaveable { mutableStateOf(showNoMatches) }
    // A bucket's kept row opens the list of that reason only (its name; null: every reason).
    var sheetOnly by rememberSaveable { mutableStateOf<String?>(null) }
    val haptics = LocalHaptics.current

    // While the screen is in front it reads the engine; while it is not, it does not watch anything.
    var inFront by remember { mutableStateOf(false) }
    LifecycleResumeEffect(controller) {
        inFront = true
        controller.open()
        onPauseOrDispose {
            inFront = false
            controller.close()
        }
    }
    // A backup that is running goes first: look again every few seconds until it is done, and only while the screen is in front (a
    // screen in the background reads nothing: the drive is not woken, the battery not used, for a page nobody sees).
    val waiting = ui.refusal == FreeUpRefusal.BACKUP_RUNNING
    LaunchedEffect(waiting, inFront) {
        while (waiting && inFront) {
            delay(WAIT_REFRESH_MS)
            controller.refresh()
        }
    }
    // Back while photos are moving stops after the batch; the screen stays until the move has ended. The top bar's arrow is the same
    // Back, and so is leaving the app: a move goes on only while a person is here to answer Android's dialogs.
    val back = { if (!controller.back()) onBack() }
    BackHandler(enabled = page.step == FreeUpStep.MOVING) { controller.back() }
    // A move goes on only while a person is here to answer Android's dialogs: leaving the app, or the screen by the tab bar, asks it to
    // stop after its batch. A turn or a change of font or language only makes the activity again: then the move goes on (its requests are
    // looked up at each call), so that is told apart.
    val activity = LocalContext.current.activity()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (activity?.isChangingConfigurations != true) controller.requestStop() }
    DisposableEffect(controller) { onDispose { if (activity?.isChangingConfigurations != true) controller.requestStop() } }
    // The screen turning itself off is ON_STOP too, and a batch can wait up to two minutes for Android's dialog: while photos move the screen
    // is kept on, so only leaving it, or switching it off by hand, stops the move (the note says both). The view is the activity's own,
    // shared with the viewer's keep-on while a video plays: this one writes only while moving, and lets go only what it set.
    val view = LocalView.current
    val moving = page.step == FreeUpStep.MOVING
    DisposableEffect(view, moving) {
        if (moving) view.keepScreenOn = true
        onDispose { if (moving) view.keepScreenOn = false }
    }

    fun act(action: FreeUpAction) {
        if (action == FreeUpAction.CHECK || action == FreeUpAction.CONFIRM_MOVE) haptics.perform(HapticFeedbackType.Confirm)
        if (controller.perform(action)) return
        when (action) {
            FreeUpAction.OPEN_TRASH -> nav.openTrash()
            FreeUpAction.FREED_UP -> nav.openFreed()
            FreeUpAction.BACK_UP_PHOTOS -> nav.openBackup()
            FreeUpAction.BACK_UP_NOW -> nav.startBackup()
            FreeUpAction.OPEN_VAULT -> nav.openVault()
            FreeUpAction.SETTINGS_PAGE -> nav.openLocationSettings()
            FreeUpAction.ALLOW_LOCATION -> nav.allowLocation()
            FreeUpAction.ALLOW_MEDIA_MANAGEMENT -> nav.allowMediaManagement()
            FreeUpAction.DRIVES -> nav.openDrives()
            FreeUpAction.SHOW_THEM -> {
                sheetOnly = null
                noMatchSheet = true
            }
            else -> Log.w(TAG, "act: a button nobody handles")
        }
    }

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { PushedTopBar(FreeUpText.TITLE, back, scroll) },
    ) { padding ->
        val motion = LocalMotion.current
        val rise = with(LocalDensity.current) { Spacing.sm.roundToPx() }
        // A step takes the place of the one before it: the new one fades in and settles up a little, the old one leaves faster. Within
        // a step the page only updates (a count, a note). Reduced motion keeps the short fade and nothing moves.
        AnimatedContent(
            targetState = page,
            contentKey = { it.step },
            transitionSpec = {
                val settle = if (motion.reduced) EnterTransition.None else slideInVertically(motion.spatial(IntOffset.VisibilityThreshold)) { rise }
                (fadeIn(motion.effects()) + settle) togetherWith fadeOut(motion.effectsFast())
            },
            label = "freeUpStep",
            modifier = Modifier.fillMaxSize(),
        ) { shown ->
            val flow = remember(shown) { shown.blocks.filterNot { it is FreeUpBlock.Text && it.detail } }
            val details = remember(shown) { shown.blocks.filterIsInstance<FreeUpBlock.Text>().filter { it.detail }.map { it.text } }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, top = padding.calculateTopPadding() + Spacing.s, bottom = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                if (shown.step == FreeUpStep.LOADING) item(key = "loading") { LoadingCard(FreeUpText.LOADING) }
                itemsIndexed(flow, key = { i, b -> "$i:${b::class.simpleName}" }) { i, block ->
                    val moves = Modifier.animateItem(fadeInSpec = motion.effects(), placementSpec = motion.spatial(IntOffset.VisibilityThreshold), fadeOutSpec = motion.effectsFast())
                    // Why it cannot start is the page's top, not one more notice: a title, a sentence and the way on.
                    if (shown.step == FreeUpStep.BLOCKED && i == 0 && block is FreeUpBlock.Note) {
                        BlockedHero(FreeUpText.refusalTitle(ui.refusal), block, alone = flow.size == 1, onAction = ::act, modifier = moves)
                    } else {
                        BlockView(block, ui, controller, onAction = ::act, onFolders = { folderSheet = true }, onKept = { why ->
                            sheetOnly = why.name
                            noMatchSheet = true
                        }, modifier = moves)
                    }
                }
                if (details.isNotEmpty()) item(key = "details") { DetailsRow(FreeUpText.HOW_IT_WORKS, details) }
            }
        }
    }

    page.confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { act(c.cancel.action) },
            title = { Text(c.title) },
            // The confirm can be long (a large font, a small screen turned sideways): it scrolls, so no sentence of it is cut off.
            text = { Text(c.text, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { act(c.confirm.action) }, modifier = Modifier.testTag(c.confirm.action.tag)) { Text(dotCase(c.confirm.label)) } },
            dismissButton = { TextButton(onClick = { act(c.cancel.action) }, modifier = Modifier.testTag(c.cancel.action.tag)) { Text(dotCase(c.cancel.label)) } },
        )
    }
    if (folderSheet) {
        FreeUpFoldersSheet(
            folders = ui.folders,
            chosen = ui.options.folders,
            onChange = controller::setFolders,
            onDismiss = { folderSheet = false },
        )
    }
    if (noMatchSheet) {
        NoMatchSheet(
            controller = controller,
            drive = ui.driveName,
            bucket = ui.bucket,
            only = sheetOnly?.let { name -> FreeUpWhy.entries.firstOrNull { it.name == name } },
            canBackUpAgain = ui.summary.backUpAgain > 0,
            onBackUpAgain = {
                noMatchSheet = false
                act(FreeUpAction.BACK_UP_AGAIN)
            },
            onDismiss = { noMatchSheet = false },
        )
    }
}

private const val TAG = "FreeUpScreen"

@Composable
private fun BlockView(
    block: FreeUpBlock,
    ui: FreeUpUi,
    controller: FreeUpController,
    onAction: (FreeUpAction) -> Unit,
    onFolders: () -> Unit,
    onKept: (FreeUpWhy) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (block) {
        is FreeUpBlock.Headline -> HeadlineCard(block, modifier)
        // Plain text starts where the text of the cards above and below it starts.
        is FreeUpBlock.Text -> Text(
            block.text,
            style = if (block.quiet) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            color = if (block.quiet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = modifier.padding(horizontal = Spacing.cardPadding),
        )
        is FreeUpBlock.Note -> Banner(
            text = block.text,
            modifier = modifier,
            icon = if (block.tone == NoteTone.WARNING) Icons.Outlined.Warning else Icons.Outlined.Info,
            tone = when (block.tone) {
                NoteTone.INFO -> BannerTone.INFO
                NoteTone.NEUTRAL -> BannerTone.NEUTRAL
                NoteTone.WARNING -> BannerTone.WARNING
            },
            actions = block.actions.map { a -> if (a.enabled) BannerAction(a.label) { onAction(a.action) } else BannerAction.disabled(a.label) },
        )
        FreeUpBlock.Choices -> ChoicesGroup(ui, controller, onFolders, modifier)
        is FreeUpBlock.Stays -> StaysCard(block, modifier)
        is FreeUpBlock.Kept -> KeptCard(block, onKept, modifier)
        is FreeUpBlock.Progress -> ProgressCard(block, showPause = ui.move == null, modifier = modifier)
        is FreeUpBlock.Buttons -> ButtonsColumn(block, onAction, modifier)
    }
}

/**
 * The headline and the line under it, read as one thing. Only a number is drawn in the display type ([HeadlineParts]): the words of
 * a headline that is a sentence are a title, so a long one wraps to two lines and not to five.
 */
@Composable
private fun HeadlineCard(h: FreeUpBlock.Headline, modifier: Modifier = Modifier) {
    val parts = remember(h.big) { HeadlineParts.of(h.big) }
    val said = listOfNotNull(h.big, h.sub).joinToString(" ")
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = modifier.fillMaxWidth().dotOutlined().semantics(mergeDescendants = true) {
            heading()
            // The number and its words are one sentence to a screen reader, as they were written.
            contentDescription = said
            // How a move ended is said when it shows (polite: it waits for what is being read).
            if (h.live) liveRegion = LiveRegionMode.Polite
        },
    ) {
        Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            if (parts.figure != null) Text(parts.figure, style = MaterialTheme.typography.displaySmall.tabular)
            if (parts.words != null) Text(parts.words, style = if (parts.figure != null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
            if (h.sub != null) Text(h.sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StaysCard(s: FreeUpBlock.Stays, modifier: Modifier = Modifier) {
    Column(modifier) {
        GroupLabel(FreeUpText.STAYS_HEADING)
        Surface(
            color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
            shape = containerShape(GalleryShape.l),
            modifier = Modifier.fillMaxWidth().dotOutlined(),
        ) {
            Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                for (row in s.rows) Text(row, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * What a bucket's check kept (13.2): "42 kept", then a row a reason, each one a button with its count (TalkBack says the words and the
 * count, then that it is a button) that opens the list of that reason. The ripple is the press state; it follows the system's
 * animation setting, as every ripple does.
 */
@Composable
private fun KeptCard(k: FreeUpBlock.Kept, onOpen: (FreeUpWhy) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        GroupLabel(k.title)
        Surface(
            color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
            shape = containerShape(GalleryShape.l),
            modifier = Modifier.fillMaxWidth().dotOutlined(),
        ) {
            Column(Modifier.padding(vertical = Spacing.xs)) {
                for (row in k.rows) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = Spacing.touchTarget)
                            .clickable(role = Role.Button, onClickLabel = BucketText.KEPT_OPEN) { onOpen(row.why) }
                            .testTag(row.tag)
                            .padding(horizontal = Spacing.cardPadding, vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(row.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(dotCase(BucketText.KEPT_OPEN), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** How far the check or the move is. The line is a polite live region, so TalkBack says it as it changes. */
@Composable
private fun ProgressCard(p: FreeUpBlock.Progress, showPause: Boolean, modifier: Modifier = Modifier) {
    // The check's pause (a backup, the battery, the network) is the check's: a move is not paused by it, so its page does not say so.
    val pause = rememberScanCondition(FreeUpWorker.JOB)?.let(FreeUpText::pausedLine)?.takeIf { showPause }
    val said = rememberSpokenProgress(p)
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = modifier.fillMaxWidth().dotOutlined().animateContentSize(LocalMotion.current.spatial()),
    ) {
        Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            // Seen at every step; said by a screen reader only at [ProgressSpeech]'s moments.
            Text(p.line, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = said
            })
            if (p.fraction != null) LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            if (p.sub != null) Text(p.sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (pause != null) Text(pause, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

/** The progress line as a screen reader has it: the one said last, which changes only when [ProgressSpeech] says it is time. */
@Composable
private fun rememberSpokenProgress(p: FreeUpBlock.Progress): String {
    var said by remember { mutableStateOf(p.line) }
    var lastFraction by remember { mutableStateOf(p.fraction) }
    var lastAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(p.line, p.fraction) {
        var now = SystemClock.elapsedRealtime()
        if (!ProgressSpeech.shouldSpeak(lastAt, lastFraction, now, p.fraction)) {
            // Not said yet: when the gap is over the line as it is by then is, so it is never left at "Moving 0 of 9,790".
            delay(ProgressSpeech.untilNextMs(lastAt, now) ?: return@LaunchedEffect)
            now = SystemClock.elapsedRealtime()
        }
        said = p.line
        lastAt = now
        lastFraction = p.fraction
    }
    return said
}

/** The primary button over the others (under them when [FreeUpBlock.Buttons.primaryLast]), one under another so a large font never squeezes a label. */
@Composable
private fun ButtonsColumn(b: FreeUpBlock.Buttons, onAction: (FreeUpAction) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        if (!b.primaryLast) b.primary?.let { PrimaryButton(it, onAction) }
        for (a in b.secondary) {
            OutlinedButton(onClick = { onAction(a.action) }, enabled = a.enabled, modifier = Modifier.fillMaxWidth().testTag(a.action.tag)) { Text(dotCase(a.label)) }
        }
        if (b.primaryLast) b.primary?.let { PrimaryButton(it, onAction) }
    }
}

@Composable
private fun PrimaryButton(a: PageAction, onAction: (FreeUpAction) -> Unit) {
    val button = Modifier.fillMaxWidth().testTag(a.action.tag)
    // Putting photos back under a warning is that warning's own step, on a page that has its filled button already: tonal, so one accent leads.
    if (a.action == FreeUpAction.PUT_BACK_GONE) {
        FilledTonalButton(onClick = { onAction(a.action) }, enabled = a.enabled, modifier = button) { Text(dotCase(a.label)) }
    } else {
        Button(onClick = { onAction(a.action) }, enabled = a.enabled, modifier = button) { Text(dotCase(a.label)) }
    }
}

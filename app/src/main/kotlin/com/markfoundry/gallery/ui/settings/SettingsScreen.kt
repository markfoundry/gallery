package com.markfoundry.gallery.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoSizeSelectActual
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.BackupStatus
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.ui.components.dot.PushedTitle
import com.markfoundry.gallery.settings.UiStyle
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Availability
import com.markfoundry.gallery.settings.Entry
import com.markfoundry.gallery.settings.Env
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.ModelHomeStates
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.settings.LookSetting
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.ui.models.rememberModelUiOrNull
import com.markfoundry.gallery.settings.PrivacyReport
import com.markfoundry.gallery.settings.Setting
import com.markfoundry.gallery.settings.SettingsBackup
import com.markfoundry.gallery.settings.SettingsIndex
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.ToggleSetting
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotBarHairline
import com.markfoundry.gallery.ui.components.dot.scrolledBarColor
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}

private sealed interface SettingsDialog {
    data class Problem(val title: String, val message: String) : SettingsDialog
    data class Restore(val result: SettingsBackup.Result.Ok, val changes: List<SettingsBackup.Change>) : SettingsDialog
    data object ResetAll : SettingsDialog
    data object RebuildIndex : SettingsDialog
}

/** The home rows that open a page, with their icons (design 5.38 groups 1 and 3; group 2 is built with the links). */
private val Page.icon: ImageVector
    get() = when (this) {
        Page.THEME -> Icons.Outlined.Palette
        Page.GRID -> Icons.Outlined.GridView
        Page.VIEWER -> Icons.Outlined.PhotoSizeSelectActual
        Page.DELETE_SHARE -> Icons.Outlined.DeleteOutline
        Page.PRIVACY -> Icons.Outlined.Shield
        Page.PEOPLE -> Icons.Outlined.Face
        Page.SMART_SEARCH -> Icons.Outlined.ImageSearch
        Page.LIVE_TEXT -> Icons.Outlined.TextFields
        Page.VAULT -> Icons.Outlined.Lock
        Page.BACKUP -> Icons.Outlined.SettingsBackupRestore
        Page.ABOUT, Page.HOME, Page.LOOK, Page.LICENCES -> Icons.Outlined.Info
    }

/**
 * Settings (design 5.38 to 5.45): the home screen with search, Simple / Advanced and the App look card, and every page
 * behind it, with its own back stack (back clears a search first, then leaves a page, then the screen). Every value is
 * read from [settings] and changed through [onSettings], the same store the other screens read, so a change shows
 * everywhere at once.
 *
 * [startPage] opens straight on a page (`settings/{page}`, a [Page.key]); back from it leaves the screen.
 * [onOpenRoute] opens other screens (`collection/TRASH`, `cleanup`, `people`, `vault`); without it the rows that would
 * need it are left out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    vm: LibraryViewModel,
    onBack: (() -> Unit)? = null,
    startPage: String? = null,
    onOpenRoute: ((String) -> Unit)? = null,
    onStartTour: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val focus = LocalFocusManager.current
    val motion = LocalMotion.current
    val access by vm.access.collectAsStateWithLifecycle()
    val canManage by vm.canManageMedia.collectAsStateWithLifecycle()
    val library by vm.items.collectAsStateWithLifecycle()
    val indexStatus by vm.indexStatus.collectAsStateWithLifecycle()
    val systemDark = isSystemInDarkTheme()
    val env = remember(systemDark, onOpenRoute != null) { Env(Build.VERSION.SDK_INT, systemDark, canOpenRoutes = onOpenRoute != null) }
    val facts = remember { readPackageFacts(context) }
    val searches = remember { OrganizeStores.recentSearches(context) }
    val recent by searches.flow.collectAsStateWithLifecycle()
    // The latest settings for callbacks that finish later (file pickers, snackbars).
    val current by rememberUpdatedState(settings)
    // Smart search: its counts read the confirmed library; switches changed here reach WorkManager.
    val smartLibrary = rememberSmartLibrary(vm)
    SmartSearchSync(settings, rememberSmartUi(smartLibrary.takeIf { settings.smartSearchEnabled }))
    // Live Text: its switches reach WorkManager from here too.
    LiveTextSync(settings, rememberLiveTextUi(smartLibrary.takeIf { settings.liveTextEnabled && settings.liveTextIndex }))

    val first = Page.of(startPage)?.takeIf { it in SettingsIndex.layout }?.key ?: Page.HOME.key
    var stack by rememberSaveable { mutableStateOf(listOf(first)) }
    var highlight by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var forward by remember { mutableStateOf(true) }
    var dialog by remember { mutableStateOf<SettingsDialog?>(null) }
    val haptics = LocalHaptics.current
    var fileWork by remember { mutableStateOf<FileWork?>(null) }
    var fileWorkClear by remember { mutableStateOf<Job?>(null) }

    // A file write or read shows on its button; "done" stays for a moment, and a new one replaces it at once.
    fun work(state: FileWork?) {
        fileWorkClear?.cancel()
        fileWork = state
        if (state == FileWork.SAVED || state == FileWork.RESTORED) {
            haptics.perform(HapticFeedbackType.Confirm)
            fileWorkClear = scope.launch {
                delay(FileWork.DONE_MS)
                fileWork = null
            }
        }
    }

    // Snackbars (design 5.46): 4 s plain, 6 s with an action, 10 s after a restore.
    fun snack(message: String, action: String? = null, millis: Long = if (action != null) 6_000 else 4_000, onAction: (() -> Unit)? = null) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val timer = launch {
                delay(millis)
                snackbar.currentSnackbarData?.dismiss()
            }
            val r = snackbar.showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Indefinite)
            timer.cancel()
            if (r == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }

    // Each page keeps its scroll position for Back into it; opening a page afresh starts at the top.
    val holder = rememberSaveableStateHolder()

    fun openPage(page: Page, key: String?) {
        focus.clearFocus()
        forward = true
        highlight = key
        holder.removeState(page.key)
        stack = stack + page.key
    }

    fun back() {
        if (stack.size > 1) {
            forward = false
            highlight = null
            stack = stack.dropLast(1)
        } else {
            onBack?.invoke()
        }
    }

    fun applyLook(look: Look) {
        val before = current
        if (look == Look.CUSTOM || before.look == look) return
        onSettings { LookPresets.apply(it, look) }
        // Dot: choosing a Look card is confirmed by touch (DESIGN-DOT 6).
        if (look == Look.DOT || before.uiStyle == UiStyle.DOT) haptics.perform(HapticFeedbackType.Confirm)
        snack("${LookPresets.of(look)?.title} look applied", "Undo") { onSettings { LookPresets.undo(it, before, look) } }
    }

    fun resetOne(setting: Setting<*>) {
        val before = current
        onSettings(SettingsIndex.resetChange(setting))
        snack("${setting.title} reset to default", "Undo") {
            onSettings { now ->
                // Undo of a look reset puts back everything the look changed; any other undo puts back the look too.
                if (setting is LookSetting) LookPresets.undo(now, before, Look.CLASSIC) else setting.copy(before, now).copy(look = before.look, lookBase = before.lookBase)
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SettingsBackup.MIME)) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = SettingsBackup.export(current)
        work(FileWork.SAVING)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null }.getOrDefault(false)
            }
            if (ok) {
                work(FileWork.SAVED)
                snack("Settings saved")
            } else {
                work(null)
                dialog = SettingsDialog.Problem("Could not save settings", "The file could not be written. Try another folder.")
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        work(FileWork.READING)
        scope.launch {
            val read = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use { SettingsBackup.readLimited(it) } } }
            work(null)
            if (read.isFailure) {
                dialog = SettingsDialog.Problem("Could not restore", "That file could not be opened.")
                return@launch
            }
            when (val r = SettingsBackup.parse(read.getOrNull(), current)) {
                is SettingsBackup.Result.Error -> dialog = SettingsDialog.Problem("Could not restore", r.message)
                is SettingsBackup.Result.Ok -> {
                    val changes = SettingsBackup.changes(current, r.settings)
                    if (changes.isEmpty()) snack(SettingsBackup.ALREADY) else dialog = SettingsDialog.Restore(r, changes)
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }

    val actions = remember(onOpenRoute, onStartTour) {
        SettingsActions(
            openPage = ::openPage,
            applyLook = ::applyLook,
            setAdvanced = { on -> onSettings { it.copy(settingsAdvanced = on) } },
            openRoute = onOpenRoute,
            openAppInfo = { context.tryStart(MediaManage.appDetailsIntent(context)) },
            openManageMedia = { if (!context.tryStart(MediaManage.settingsIntent(context))) context.tryStart(MediaManage.appDetailsIntent(context)) },
            requestPhotos = { permissionLauncher.launch(MediaAccess.permissionsToRequest()) },
            saveFile = { exportLauncher.launch(SettingsBackup.fileName(LocalDate.now().toString())) },
            restoreFile = { importLauncher.launch(SettingsBackup.OPEN_TYPES) },
            resetAll = { dialog = SettingsDialog.ResetAll },
            clearSearches = {
                val before = searches.flow.value
                searches.update { emptyList() }
                snack("Recent searches cleared", "Undo") { searches.update { before } }
            },
            rebuildIndex = { dialog = SettingsDialog.RebuildIndex },
            // The page it was started from comes back when the tour ends; the stack is read at the tap.
            startTour = onStartTour?.let { start -> { start(stack.last()) } },
        )
    }
    // index3: a rebuild says how it ended once it has (design 5.46 snackbar rules).
    var wasRebuilding by remember { mutableStateOf(indexStatus.rebuilding) }
    LaunchedEffect(indexStatus) {
        if (wasRebuilding && !indexStatus.rebuilding) {
            snack(if (indexStatus.failed) "Could not rebuild the library index. Try again in a moment." else "Library index rebuilt")
        }
        wasRebuilding = indexStatus.rebuilding
    }

    val ctx = PageContext(
        settings = settings,
        env = env,
        advanced = settings.settingsAdvanced,
        highlight = highlight,
        onChange = onSettings,
        onReset = ::resetOne,
        actions = actions,
        items = library.orEmpty().take(PREVIEW_ITEMS),
        facts = facts,
        access = access,
        manage = MediaManage.status(canManage),
        recentSearches = recent.size,
        fileWork = fileWork,
        indexStatus = indexStatus,
        smartLibrary = smartLibrary,
    )

    BackHandler(enabled = stack.size > 1) { back() }
    BackHandler(enabled = stack.size == 1 && query.isNotEmpty()) {
        query = ""
        focus.clearFocus()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        AnimatedContent(
            targetState = stack.last(),
            transitionSpec = {
                when {
                    motion.reduced -> fadeIn(motion.effects()) togetherWith fadeOut(motion.effects())
                    forward -> (fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = 0.96f)) togetherWith fadeOut(motion.effectsFast())
                    else -> fadeIn(motion.effects()) togetherWith (fadeOut(motion.effects()) + scaleOut(motion.spatial(), targetScale = 0.9f))
                }
            },
            modifier = Modifier.fillMaxSize().padding(pad),
            label = "settingsPage",
        ) { key ->
            holder.SaveableStateProvider(key) {
                val page = Page.of(key) ?: Page.HOME
                PageScaffold(page.title, onBack = if (stack.size > 1 || onBack != null) ::back else null) { list ->
                    if (page == Page.HOME) {
                        HomeContent(ctx, query, onQuery = { query = it }, list, onDone = { focus.clearFocus() })
                    } else {
                        SettingsPageList(page, ctx, list)
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is SettingsDialog.Problem -> ProblemDialog(d.title, d.message) { dialog = null }
        is SettingsDialog.Restore -> RestorePreviewDialog(
            d.changes, d.result.newer, d.result.notes,
            onCancel = { dialog = null },
            onRestore = {
                dialog = null
                val before = current
                onSettings { now -> SettingsBackup.keepBookkeeping(d.result.settings, now) }
                work(FileWork.RESTORED)
                snack("Settings restored", "Undo", millis = 10_000) { onSettings { now -> SettingsBackup.keepBookkeeping(before, now) } }
            },
        )
        SettingsDialog.RebuildIndex -> RebuildIndexDialog(
            onCancel = { dialog = null },
            onRebuild = {
                dialog = null
                vm.rebuildIndex()
            },
        )
        SettingsDialog.ResetAll -> ResetAllDialog(
            onCancel = { dialog = null },
            onReset = {
                dialog = null
                val before = current
                onSettings { now -> SettingsBackup.keepBookkeeping(AppSettings(), now) }
                snack("All settings reset", "Undo") { onSettings { now -> SettingsBackup.keepBookkeeping(before, now) } }
            },
        )
    }
}

/** A pushed screen's top bar (design 6.1): back, the title, transparent until content scrolls under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageScaffold(title: String, onBack: (() -> Unit)?, content: @Composable (LazyListState) -> Unit) {
    val list = rememberLazyListState()
    val behavior = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize().nestedScroll(behavior.nestedScrollConnection)) {
        TopAppBar(
            modifier = Modifier.dotBarHairline { behavior.state.overlappedFraction },
            windowInsets = topBarInsets(),
            title = { PushedTitle(title) },
            navigationIcon = { if (onBack != null) ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack)) },
            expandedHeight = LocalLookTokens.current.topBarHeight,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                scrolledContainerColor = scrolledBarColor(MaterialTheme.colorScheme.surfaceContainer),
            ),
            scrollBehavior = behavior,
        )
        content(list)
    }
}

/** The labels of the three groups of rows on the home screen. */
internal const val HOME_LOOK = "Look and behaviour"
internal const val HOME_FEATURES = "Features"
internal const val HOME_APP = "App"

/** People's switch and whether the Vault is set up, read from their files (never by opening them). */
private data class AreaFacts(val peopleOn: Boolean, val vaultSetUp: Boolean)

/** One home row: a page, or a link to another screen. */
private data class HomeRow(val key: String, val title: String, val summary: String, val icon: ImageVector, val onClick: () -> Unit)

@Composable
private fun HomeContent(ctx: PageContext, query: String, onQuery: (String) -> Unit, list: LazyListState, onDone: () -> Unit) {
    val context = LocalContext.current
    val s = ctx.settings
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    val areas by produceState<AreaFacts?>(null, resumes) {
        value = withContext(Dispatchers.IO) { readOnDevice(context).let { AreaFacts(it.peopleOn, it.vaultSetUp) } }
    }
    // usbbackup: the photo backup's one line (its last run), read from the backup's own files.
    val photoBackup by produceState(BackupStatus.NOT_SET_UP, resumes) {
        // The first call of BackupStores.config reads its file: off the main thread, with the rest.
        value = withContext(Dispatchers.IO) {
            val config = BackupStores.config(context).flow.value
            BackupStatus.settingsLine(config.hasDestination, BackupStatus.readLastRun(context, config))
        }
    }
    val hits = remember(query, s, ctx.env) { SettingsRegistry.search(query, s, ctx.env) }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) onDone() }

    val consent by remember(context) { ModelRuntime.get(context).consent.flow }.collectAsStateWithLifecycle()
    val privacy = PrivacyReport.summary(ctx.facts.requested, consent)
    // A feature that is on without its model files says so on its row instead of "On".
    // The download state is null until the work data has loaded, and a row then keeps its "On" instead of flashing a warning.
    val smartPhase = remember(context) { SmartRuntime.get(context).models }.collectAsStateWithLifecycle().value.phase
    val smart = ModelHomeStates.smart(smartPhase, rememberModelUiOrNull(ModelCatalog.CLIP).value)
    val liveText = ModelHomeStates.of(rememberModelUiOrNull(ModelCatalog.OCR).value)
    fun page(p: Page, summary: String = SettingsIndex.summary(p, s, ctx.env, privacy, smart, liveText)) =
        HomeRow(p.key, p.title, summary, p.icon) { ctx.actions.openPage(p, null) }

    // Three labelled groups: how the app looks and behaves, its features (each a page or a screen of its own), and the app itself.
    val groups: List<Pair<String, List<HomeRow>>> = buildList {
        add(HOME_LOOK to listOf(page(Page.THEME), page(Page.GRID), page(Page.VIEWER), page(Page.DELETE_SHARE), page(Page.PRIVACY)))
        add(
            HOME_FEATURES to buildList {
                // Smart search (owner request 12-25): a settings page of its own, next to People.
                add(page(Page.SMART_SEARCH))
                add(page(Page.LIVE_TEXT))
                val open = ctx.actions.openRoute
                if (open != null) {
                    val a = areas
                    add(HomeRow("people", "People", if (a?.peopleOn == true) "On, face data stays on this phone" else "Off", Page.PEOPLE.icon) { open("people") })
                    add(HomeRow("vault", "Vault", if (a?.vaultSetUp == true) "Set up, locked with your PIN" else "Not set up", Page.VAULT.icon) { open("vault") })
                    // "Backup" is the photo backup (usbbackup); the settings file is in the last group, under its own name, so the two cannot be mixed up.
                    add(HomeRow("photobackup", "Backup", photoBackup, Icons.Outlined.Backup) { open("backup") })
                }
            },
        )
        add(HOME_APP to listOf(page(Page.BACKUP), page(Page.ABOUT, "Version ${ctx.facts.versionName}, licences")))
    }

    val motion = LocalMotion.current
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
    ) {
        // Every line fades in and out and the rest slide into place, so typing filters the results smoothly and
        // clearing the query brings the home rows back the same way.
        val animated: LazyItemScope.() -> Modifier = {
            Modifier.animateItem(motion.effects(), motion.spatial(IntOffset.VisibilityThreshold), motion.effects())
        }
        item(key = "search") { SearchField(query, onQuery, onDone) }
        if (query.isBlank()) {
            item(key = "mode") {
                SegmentedChoice(
                    labels = listOf("Simple", "Advanced"),
                    selected = if (ctx.advanced) 1 else 0,
                    onSelect = { ctx.actions.setAdvanced(it == 1) },
                    description = "Settings shown",
                    modifier = animated().padding(vertical = Spacing.s),
                )
            }
            item(key = "look") {
                Box(animated()) {
                    HomeLookCard(s, ctx.items, onApply = ctx.actions.applyLook, onOpen = { ctx.actions.openPage(Page.LOOK, null) }, highlight = false)
                }
            }
            groups.forEachIndexed { gi, (label, rows) ->
                item(key = "gap-$gi") { Spacer(animated().height(Spacing.groupGap - Spacing.groupItemGap * 2)) }
                item(key = "label-$gi") { GroupLabel(label, animated()) }
                itemsIndexed(rows, key = { _, r -> "home-${r.key}" }) { i, r ->
                    NavRow(r.title, r.summary.ifEmpty { null }, segmentShape(i, rows.size), onClick = r.onClick, modifier = animated(), icon = r.icon)
                }
            }
        } else {
            item(key = "count") {
                RollingText(
                    when (hits.size) {
                        0 -> "No results"
                        1 -> "1 result"
                        else -> "${hits.size} results"
                    },
                    MaterialTheme.typography.labelLarge,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    animated().padding(start = Spacing.xs, top = Spacing.s, bottom = Spacing.xs).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (hits.isEmpty()) {
                item(key = "none") {
                    Box(animated().fillMaxWidth().fillParentMaxHeight(0.7f)) {
                        EmptyState(Icons.Outlined.SearchOff, "No setting matches \"${query.trim()}\"", body = "Try a word like dark, columns, location or backup.")
                    }
                }
            } else {
                itemsIndexed(hits, key = { _, e -> "hit-${e.key}" }) { i, e ->
                    Box(animated()) { ResultRow(e, segmentShape(i, hits.size), ctx) }
                }
            }
        }
    }
}

/**
 * A search result (design 5.38): the setting's title, its page as a breadcrumb, and the switch itself when it is one.
 * A tap opens the page, scrolls to the row and flashes it.
 */
@Composable
private fun ResultRow(e: Entry, shape: androidx.compose.ui.graphics.Shape, ctx: PageContext) {
    val s = ctx.settings
    val haptics = LocalHaptics.current
    val page = SettingsIndex.pageOf(e.key) ?: Page.HOME
    val title = if (e === SettingsRegistry.sortDescending) SettingsIndex.descendingTitle(s.sortKey) else e.title
    val toggle = e as? ToggleSetting
    val enabled = toggle != null && toggle.availability(s, ctx.env) !is Availability.Disabled
    val checked = toggle?.get(s) == true
    fun set(on: Boolean) {
        if (toggle == null) return
        haptics.perform(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
        ctx.onChange(SettingsIndex.change(toggle, on))
    }
    // The switch is part of the row for a screen reader: the row says its state and offers Turn on or Turn off, and the
    // switch (still tappable) is not a second, unnamed control.
    RowSurface(
        shape,
        onClick = { ctx.actions.openPage(page, e.key) },
        role = androidx.compose.ui.semantics.Role.Button,
        onClickLabel = "Open ${page.title}",
        semantics = if (toggle == null) null else ({
            stateDescription = if (checked) "On" else "Off"
            if (enabled) customActions = listOf(CustomAccessibilityAction(if (checked) "Turn off" else "Turn on") { set(!checked); true })
        }),
    ) {
        RowContent(title, SettingsIndex.breadcrumb(e.key)) {
            if (toggle != null) {
                SettingSwitch(checked, enabled, onChange = ::set, modifier = Modifier.clearAndSetSemantics {})
            } else {
                Chevron()
            }
        }
    }
}

/** The 48 dp, full-round search field (design 5.38). */
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, onDone: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .height(Spacing.touchTarget)
            .clip(CircleShape)
            // Dot: no fill, a 1 dp `outline` capsule (the input border role, DESIGN-DOT 3.1).
            .then(if (LocalUiStyle.current.isDot) Modifier.border(DotSizes.outline, c.outline, CircleShape) else Modifier.background(c.surfaceContainerHigh))
            .padding(start = Spacing.m, end = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = c.onSurfaceVariant)
        Box(Modifier.weight(1f).padding(horizontal = Spacing.sm), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text("Search settings", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant, maxLines = 1)
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface),
                cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onDone() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search settings" },
            )
        }
        val motion = LocalMotion.current
        AnimatedVisibility(
            query.isNotEmpty(),
            enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = 0.6f),
            exit = fadeOut(motion.effects()) + scaleOut(motion.spatialFast(), targetScale = 0.6f),
        ) {
            IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
        }
    }
}

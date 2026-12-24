package com.markfoundry.gallery.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoSizeSelectActual
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.CardEntry
import com.markfoundry.gallery.settings.ChoiceSetting
import com.markfoundry.gallery.settings.Entry
import com.markfoundry.gallery.settings.Env
import com.markfoundry.gallery.settings.IntSetting
import com.markfoundry.gallery.settings.IntStyle
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.LookSetting
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.settings.Section
import com.markfoundry.gallery.settings.Setting
import com.markfoundry.gallery.settings.SettingsBackup
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.ToggleSetting
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Section.icon: ImageVector
    get() = when (this) {
        Section.APPEARANCE -> Icons.Outlined.Palette
        Section.GRID -> Icons.Outlined.GridView
        Section.VIEWER -> Icons.Outlined.PhotoSizeSelectActual
        Section.DELETE_SHARE -> Icons.Outlined.DeleteOutline
        Section.LIBRARY -> Icons.Outlined.PrivacyTip
        Section.BACKUP -> Icons.Outlined.SettingsBackupRestore
        Section.ABOUT -> Icons.Outlined.Info
    }

/** One line of the settings list: a section header, the grid preview, or an entry in a rounded group. */
private sealed interface Item {
    val key: String

    data class Header(val section: Section, val changed: Int, val small: Boolean) : Item {
        override val key get() = "header-${section.name}"
    }

    data class Row(val entry: Entry, val position: Position, val advancedTag: Boolean) : Item {
        override val key get() = "entry-${entry.key}"
    }

    data class Preview(val position: Position) : Item {
        override val key get() = "grid-preview"
    }
}

private fun positionOf(index: Int, count: Int) = when {
    count == 1 -> Position.ONLY
    index == 0 -> Position.FIRST
    index == count - 1 -> Position.LAST
    else -> Position.MIDDLE
}

/** The normal screen: every section with its entries; Simple mode drops the advanced ones. */
private fun browseItems(s: AppSettings, env: Env, advanced: Boolean): List<Item> = buildList {
    for (section in Section.entries) {
        val entries = SettingsRegistry.sectionEntries(section, s, env, advanced)
        if (entries.isEmpty()) continue
        add(Item.Header(section, SettingsRegistry.changedCount(section, s), small = false))
        val preview = section == Section.GRID
        val count = entries.size + if (preview) 1 else 0
        if (preview) add(Item.Preview(positionOf(0, count)))
        entries.forEachIndexed { i, e -> add(Item.Row(e, positionOf(i + if (preview) 1 else 0, count), advancedTag = false)) }
    }
}

/** Search results, grouped under their section, sections in order of their best match. */
private fun searchItems(query: String, s: AppSettings, env: Env, advanced: Boolean): List<Item> {
    val hits = SettingsRegistry.search(query, s, env)
    return buildList {
        for ((section, group) in hits.groupBy { it.section }) {
            add(Item.Header(section, 0, small = true))
            group.forEachIndexed { i, e ->
                add(Item.Row(e, positionOf(i, group.size), advancedTag = !advanced && !e.simple))
            }
        }
    }
}

private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}

private sealed interface Dialog {
    data class ImportNotes(val count: Int, val notes: List<String>, val undo: () -> Unit) : Dialog
    data class Problem(val title: String, val message: String) : Dialog
    data object ConfirmResetAll : Dialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    vm: LibraryViewModel,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val haptics = LocalHapticFeedback.current
    val focus = LocalFocusManager.current
    val access by vm.access.collectAsStateWithLifecycle()
    val canManage by vm.canManageMedia.collectAsStateWithLifecycle()
    val env = remember { Env(Build.VERSION.SDK_INT) }
    val facts = remember { readPackageFacts(context) }

    var query by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    val listState = rememberLazyListState()
    val barState = rememberTopAppBarState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(barState)

    // The latest settings for callbacks that finish later (file pickers, snackbars).
    val current by rememberUpdatedState(settings)

    fun buzz(type: HapticFeedbackType) {
        if (current.haptics) haptics.performHapticFeedback(type)
    }

    fun showUndo(message: String, undo: (() -> Unit)?) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(
                message,
                actionLabel = if (undo != null) "Undo" else null,
                duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) undo?.invoke()
        }
    }

    // Keep this phone's bookkeeping (e.g. whether the media management offer was answered) across restores.
    fun restore(snapshot: AppSettings) = onSettings { now -> snapshot.copy(manageMediaPrompted = now.manageMediaPrompted) }

    fun applyLook(look: Look) {
        focus.clearFocus()
        val before = current
        if (before.look == look) return
        buzz(HapticFeedbackType.Confirm)
        onSettings { LookPresets.apply(it, look) }
        showUndo("${LookPresets.of(look)?.title} look applied") { onSettings { LookPresets.undo(it, before, look) } }
    }

    fun resetOne(setting: Setting<*>) {
        val before = current
        buzz(HapticFeedbackType.Confirm)
        onSettings { setting.reset(it) }
        showUndo("${setting.title} reset to ${setting.label(setting.reset(before))}") {
            onSettings { now ->
                // Undo of a look reset puts back everything the look changed.
                if (setting is LookSetting) LookPresets.undo(now, before, Look.CLASSIC) else setting.copy(before, now)
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SettingsBackup.MIME)) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = SettingsBackup.export(current)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null }.getOrDefault(false)
            }
            if (ok) {
                showUndo("Settings exported", null)
            } else {
                dialog = Dialog.Problem("Could not export", "The file could not be written. Try another folder.")
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val read = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { SettingsBackup.readLimited(it) } }
            }
            if (read.isFailure) {
                dialog = Dialog.Problem("Could not import", "That file could not be opened.")
                return@launch
            }
            val before = current
            when (val r = SettingsBackup.parse(read.getOrNull(), before)) {
                is SettingsBackup.Result.Error -> dialog = Dialog.Problem("Could not import", r.message)
                is SettingsBackup.Result.Ok -> {
                    if (r.changed == 0 && r.notes.isEmpty()) {
                        showUndo("That file matches your settings already", null)
                        return@launch
                    }
                    onSettings { now -> r.settings.copy(manageMediaPrompted = now.manageMediaPrompted) }
                    buzz(HapticFeedbackType.Confirm)
                    val label = "Imported: ${SettingsBackup.plural(r.changed, "setting")} changed"
                    if (r.notes.isEmpty()) showUndo(label) { restore(before) } else dialog = Dialog.ImportNotes(r.changed, r.notes) { restore(before) }
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }

    // The keyboard goes away when the list moves, so results and snackbars are not hidden behind it.
    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) focus.clearFocus() }

    // AppRoot's bottom bar sits under this screen and is already covered by the keyboard: only pad the rest.
    val density = LocalDensity.current
    var belowPx by remember { mutableIntStateOf(0) }

    BackHandler(enabled = query.isNotEmpty()) {
        query = ""
        focus.clearFocus()
    }

    val items = remember(settings, query, advanced, env) {
        if (query.isBlank()) browseItems(settings, env, advanced) else searchItems(query, settings, env, advanced)
    }
    val totalVisible = remember(settings, env) { SettingsRegistry.settings.count { SettingsRegistry.visible(it, settings, env) } }
    val simpleVisible = remember(settings, env) { SettingsRegistry.settings.count { it.simple && SettingsRegistry.visible(it, settings, env) } }

    Scaffold(
        modifier = Modifier
            .nestedScroll(scroll.nestedScrollConnection)
            .onGloballyPositioned { c ->
                belowPx = (c.findRootCoordinates().size.height - c.boundsInRoot().bottom).roundToInt().coerceAtLeast(0)
            },
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                LargeTopAppBar(
                    title = { Text("Settings") },
                    navigationIcon = {
                        if (onBack != null) ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack))
                    },
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.background,
                    ),
                )
                SearchField(query, onQuery = { query = it }, onDone = { focus.clearFocus() })
            }
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(PaddingValues(bottom = with(density) { belowPx.toDp() }))
                .imePadding(),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (query.isBlank()) {
                item(key = "mode") {
                    ModeSwitch(advanced, simpleVisible, totalVisible, Modifier.animateItem()) {
                        buzz(HapticFeedbackType.SegmentTick)
                        advanced = it
                    }
                }
            } else if (items.isEmpty()) {
                item(key = "empty") { NoResults(query, Modifier.animateItem()) }
            }
            items(items, key = { it.key }, contentType = { it::class }) { item ->
                val mod = Modifier.animateItem()
                when (item) {
                    is Item.Header -> SectionHeader(item.section, item.changed, item.small, mod)
                    is Item.Preview -> Segment(item.position, mod) { GridPreview(settings) }
                    is Item.Row -> Segment(item.position, mod) {
                        EntryContent(
                            entry = item.entry,
                            settings = settings,
                            env = env,
                            advancedTag = item.advancedTag,
                            onSettings = onSettings,
                            buzz = ::buzz,
                            onReset = ::resetOne,
                            onApplyLook = ::applyLook,
                            cards = CardActions(
                                access = access,
                                manage = MediaManage.status(canManage),
                                facts = facts,
                                changedTotal = SettingsRegistry.settings.count { it.isChanged(settings) },
                                onSelectMore = {
                                    focus.clearFocus()
                                    permissionLauncher.launch(MediaAccess.permissionsToRequest())
                                },
                                onAppSettings = {
                                    focus.clearFocus()
                                    context.tryStart(MediaManage.appDetailsIntent(context))
                                },
                                onManage = {
                                    focus.clearFocus()
                                    if (!context.tryStart(MediaManage.settingsIntent(context))) context.tryStart(MediaManage.appDetailsIntent(context))
                                },
                                onExport = {
                                    focus.clearFocus()
                                    exportLauncher.launch(SettingsBackup.fileName(LocalDate.now().toString()))
                                },
                                onImport = {
                                    focus.clearFocus()
                                    importLauncher.launch(SettingsBackup.OPEN_TYPES)
                                },
                                onResetAll = {
                                    focus.clearFocus()
                                    dialog = Dialog.ConfirmResetAll
                                },
                            ),
                        )
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is Dialog.Problem -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(d.title) },
            text = { Text(d.message) },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("OK") } },
        )
        is Dialog.ImportNotes -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Settings imported") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${SettingsBackup.plural(d.count, "setting")} changed. A few things needed adjusting:")
                    for (note in d.notes) Text("- $note", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("Keep") } },
            dismissButton = {
                TextButton(onClick = {
                    d.undo()
                    dialog = null
                }) { Text("Undo import") }
            },
        )
        Dialog.ConfirmResetAll -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Reset all settings?") },
            text = { Text("Every setting goes back to how the app came. Your photos are not touched, and you can undo this.") },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    val before = current
                    restore(AppSettings())
                    buzz(HapticFeedbackType.Confirm)
                    showUndo("All settings reset") { restore(before) }
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
    }
}

/** Everything the cards need from outside the registry. */
private class CardActions(
    val access: com.markfoundry.gallery.data.Access,
    val manage: com.markfoundry.gallery.data.ManageStatus,
    val facts: PackageFacts,
    val changedTotal: Int,
    val onSelectMore: () -> Unit,
    val onAppSettings: () -> Unit,
    val onManage: () -> Unit,
    val onExport: () -> Unit,
    val onImport: () -> Unit,
    val onResetAll: () -> Unit,
)

@Composable
private fun EntryContent(
    entry: Entry,
    settings: AppSettings,
    env: Env,
    advancedTag: Boolean,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    buzz: (HapticFeedbackType) -> Unit,
    onReset: (Setting<*>) -> Unit,
    onApplyLook: (Look) -> Unit,
    cards: CardActions,
) {
    if (entry is Setting<*>) {
        val rowEnv = RowEnv(settings, entry.availability(settings, env), advancedTag, onSettings, { onReset(entry) }, buzz)
        when (entry) {
            is LookSetting -> LookPicker(entry, rowEnv, onApplyLook)
            is ToggleSetting -> ToggleRow(entry, rowEnv)
            is ChoiceSetting<*> -> ChoiceRow(entry, rowEnv)
            is IntSetting -> if (entry.style == IntStyle.ACCENT) AccentRow(entry, rowEnv) else SliderRow(entry, rowEnv)
        }
        return
    }
    when (entry as CardEntry) {
        SettingsRegistry.Cards.access -> AccessCard(cards.access, cards.onSelectMore, cards.onAppSettings)
        SettingsRegistry.Cards.mediaManagement -> MediaManagementCard(cards.manage, cards.onManage)
        SettingsRegistry.Cards.privacy -> PrivacyCard(cards.facts.requested)
        SettingsRegistry.Cards.backup -> BackupCard(cards.onExport, cards.onImport)
        SettingsRegistry.Cards.resetAll -> ResetAllCard(cards.changedTotal, cards.onResetAll)
        SettingsRegistry.Cards.about -> AboutCard(cards.facts)
        else -> Unit
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, onDone: () -> Unit) {
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text("Search settings") },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
            }
        },
        singleLine = true,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onDone() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun ModeSwitch(advanced: Boolean, simpleCount: Int, total: Int, modifier: Modifier, onChange: (Boolean) -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(selected = !advanced, onClick = { onChange(false) }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("Simple") }
            SegmentedButton(selected = advanced, onClick = { onChange(true) }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("Advanced") }
        }
        Text(
            if (advanced) "All $total settings." else "The $simpleCount everyday settings. Search finds all $total.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
    }
}

@Composable
private fun SectionHeader(section: Section, changed: Int, small: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    if (small) {
        Text(
            section.title,
            style = MaterialTheme.typography.labelLarge,
            color = c.primary,
            modifier = modifier.padding(start = 32.dp, top = 20.dp, bottom = 6.dp).semantics { heading() },
        )
        return
    }
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 10.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(c.secondaryContainer, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
            Icon(section.icon, contentDescription = null, tint = c.onSecondaryContainer, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(section.title, style = MaterialTheme.typography.titleLarge)
            Text(section.blurb, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
        if (changed > 0) {
            Text(
                "$changed changed",
                style = MaterialTheme.typography.labelMedium,
                color = c.onPrimaryContainer,
                modifier = Modifier.background(c.primaryContainer, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun NoResults(query: String, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.SearchOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
        }
        Text("Nothing matches \"$query\"", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp), textAlign = TextAlign.Center)
        Text(
            "Try a word like dark, columns, location or backup.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

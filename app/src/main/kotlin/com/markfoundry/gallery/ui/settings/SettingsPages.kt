package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.icon.AppIconPolicy
import com.markfoundry.gallery.settings.UiStyle
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.IndexStatus
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.smart.SmartLibrary
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.CardEntry
import com.markfoundry.gallery.settings.ChoiceSetting
import com.markfoundry.gallery.settings.Entry
import com.markfoundry.gallery.settings.Env
import com.markfoundry.gallery.settings.IntSetting
import com.markfoundry.gallery.settings.IntStyle
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.LookSetting
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.settings.Setting
import com.markfoundry.gallery.settings.SettingsIndex
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.settings.ToggleSetting
import com.markfoundry.gallery.ui.components.PRESS_SCALE_KEY
import com.markfoundry.gallery.ui.privacy.PrivateFoldersRows
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.models.AllowDownloadsRow
import com.markfoundry.gallery.ui.models.DownloadOnMobileRow
import com.markfoundry.gallery.ui.models.DownloadedModelsRows
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.accentScheme
import com.markfoundry.gallery.ui.theme.isAppDark

/** What the screen does for its pages: open things, apply a look, the file pickers and the shared stores. */
@Stable
class SettingsActions(
    val openPage: (Page, String?) -> Unit,
    val applyLook: (Look) -> Unit,
    val setAdvanced: (Boolean) -> Unit,
    /** Opens another screen of the app (`collection/TRASH`, `cleanup`, `people`, `vault`); null when not wired. */
    val openRoute: ((String) -> Unit)?,
    val openAppInfo: () -> Unit,
    val openManageMedia: () -> Unit,
    val requestPhotos: () -> Unit,
    val saveFile: () -> Unit,
    val restoreFile: () -> Unit,
    val resetAll: () -> Unit,
    val clearSearches: () -> Unit,
    /** index3: asks to rebuild the library index (the screen confirms first). */
    val rebuildIndex: () -> Unit = {},
    /** setupdl: starts the app tour on the Photos grid; null when the screen is not inside the app (then the row does nothing). */
    val startTour: (() -> Unit)? = null,
)

/** Everything a page draws from: the values, the phone, the mode, the row to flash, and how to change things. */
class PageContext(
    val settings: AppSettings,
    val env: Env,
    val advanced: Boolean,
    /** The entry a search result opened: scrolled to, flashed once, and shown even if it is Advanced-only. */
    val highlight: String?,
    val onChange: ((AppSettings) -> AppSettings) -> Unit,
    val onReset: (Setting<*>) -> Unit,
    val actions: SettingsActions,
    val items: List<MediaItem>,
    val facts: PackageFacts,
    val access: Access,
    val manage: ManageStatus,
    val recentSearches: Int,
    /** A settings file being written or read, or just done (the Backup buttons show it). */
    val fileWork: FileWork? = null,
    /** index3: the library index, for "Rebuild library index". */
    val indexStatus: IndexStatus = IndexStatus(),
    /** Smart search: the confirmed library for its counts ([rememberSmartLibrary]); null until confirmed. */
    val smartLibrary: SmartLibrary? = null,
) {
    fun rowEnv(setting: Setting<*>) = RowEnv(setting.availability(settings, env), onChange, onReset, highlight == setting.key)
}

/** One line of a page's list. */
private sealed interface PageItem {
    val key: String

    data class Top(override val key: String) : PageItem
    data class Gap(override val key: String) : PageItem
    data class Label(override val key: String, val text: String) : PageItem
    data class Row(val entry: Entry, val index: Int, val count: Int) : PageItem {
        override val key: String get() = entry.key
    }
    data class Bottom(override val key: String) : PageItem
    data class Note(override val key: String, val text: String) : PageItem
}

private fun pageItems(page: Page, ctx: PageContext): List<PageItem> = buildList {
    if (page == Page.LOOK) add(PageItem.Top("preview"))
    SettingsIndex.shown(page, ctx.settings, ctx.env, ctx.advanced, reveal = ctx.highlight).forEachIndexed { gi, shown ->
        // Keyed by the group, not its position, so a group that appears in Advanced animates in instead of renaming others.
        val id = shown.group.keys.first()
        if (gi > 0 || page == Page.LOOK) add(PageItem.Gap("gap-$id"))
        shown.group.label?.let { add(PageItem.Label("label-$id", it)) }
        shown.entries.forEachIndexed { i, e -> add(PageItem.Row(e, i, shown.entries.size)) }
        if (ctx.settings.uiStyle == UiStyle.DOT && SettingsRegistry.accent.key in shown.group.keys) {
            add(PageItem.Note("note-$id", SettingsRegistry.DOT_COLOURS_KEPT))
        }
    }
    if (page == Page.LOOK) add(PageItem.Bottom("look-footer"))
}

/**
 * A settings page: its groups as segmented lists (design 6.5), in a lazy list so a search result can scroll to its
 * row. Rows a page draws its own way (looks, accents, permissions, the backup buttons) come from [EntryRow].
 */
@Composable
fun SettingsPageList(page: Page, ctx: PageContext, state: LazyListState, modifier: Modifier = Modifier) {
    val list = pageItems(page, ctx)
    val motion = LocalMotion.current
    LaunchedEffect(ctx.highlight) {
        val i = list.indexOfFirst { it.key == ctx.highlight }
        if (i >= 0) state.animateScrollToItem(i)
    }
    LazyColumn(
        state = state,
        modifier = modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
    ) {
        items(list, key = { it.key }, contentType = { it::class }) { item ->
            // Rows that Simple hides, Advanced reveals or a rule adds fade in and the rest slide to make room.
            Box(Modifier.animateItem(motion.effects(), motion.spatial(IntOffset.VisibilityThreshold), motion.effects())) {
                when (item) {
                    is PageItem.Top -> LookPreviewCard(ctx.settings, ctx.items)
                    is PageItem.Gap -> Spacer(Modifier.height(Spacing.groupGap - Spacing.groupItemGap * 2))
                    is PageItem.Label -> GroupLabel(item.text)
                    is PageItem.Row -> EntryRow(item.entry, segmentShape(item.index, item.count), ctx)
                    is PageItem.Note -> Text(
                        item.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Spacing.xs, top = Spacing.xs, end = Spacing.xs),
                    )
                    is PageItem.Bottom -> LookFooter(ctx.settings, ctx.advanced, onAdvanced = { ctx.actions.setAdvanced(true) }, onApply = ctx.actions.applyLook)
                }
            }
        }
    }
}

/** The row for one entry: the generic controls by type, and the special rows by key. */
@Composable
fun EntryRow(entry: Entry, shape: Shape, ctx: PageContext) {
    val s = ctx.settings
    val r = SettingsRegistry
    when (entry) {
        is LookSetting -> LookChoices(s, ctx.actions.applyLook, highlight = ctx.highlight == entry.key)
        is ToggleSetting -> when (entry) {
            r.sortDescending -> ToggleRow(entry, s, ctx.rowEnv(entry), shape, title = SettingsIndex.descendingTitle(s.sortKey), supporting = null)
            else -> ToggleRow(entry, s, ctx.rowEnv(entry), shape)
        }
        is ChoiceSetting<*> -> when (entry) {
            r.gridDirection -> DirectionRow(r.gridDirection, s, ctx.rowEnv(entry), shape)
            else -> ChoiceRow(entry, s, ctx.rowEnv(entry), shape)
        }
        is IntSetting -> when {
            entry.style == IntStyle.ACCENT -> AccentRow(entry, s, ctx.rowEnv(entry), shape)
            entry.style == IntStyle.STEPPER -> StepperRow(entry, s, ctx.rowEnv(entry), shape)
            entry === r.textScale -> SliderRow(entry, s, ctx.rowEnv(entry), shape) { draft -> TextSample(draft, entry.get(s)) }
            else -> SliderRow(entry, s, ctx.rowEnv(entry), shape)
        }
        is CardEntry -> CardRow(entry, shape, ctx)
    }
}

/**
 * The icon of each card row that [CardRow] builds itself and that has an icon well, by card key: such a row draws its icon from
 * here and has none when its key is not here. These keys ARE [SettingsIndex.iconWellCards] (CardIconsTest holds them equal), so
 * SettingsIndexTest's rule (a well on every row of a group or on none) is about the rows drawn. Rows that are composables of their
 * own (the licences link, the model rows, the Smart search and Live Text cards) draw their own icons and sit alone in their group.
 */
internal val cardWellIcons: Map<String, () -> ImageVector> = SettingsRegistry.Cards.let { c ->
    mapOf(
        c.trashFirst.key to { Icons.Outlined.DeleteOutline },
        c.openTrash.key to { Icons.Outlined.RestoreFromTrash },
        c.freeUpSpace.key to { Icons.Outlined.CleaningServices },
        c.mediaManagement.key to { Icons.Outlined.AdminPanelSettings },
        c.allowDownloads.key to { Icons.Outlined.CloudDownload },
        c.downloadOnMobile.key to { Icons.Outlined.SignalCellularAlt },
    )
}

@Composable
private fun CardRow(card: CardEntry, shape: Shape, ctx: PageContext) {
    val c = SettingsRegistry.Cards
    val flash = ctx.highlight == card.key
    val icon = cardWellIcons[card.key]?.invoke()
    when (card) {
        c.lookLink -> LookLink(onOpen = { ctx.actions.openPage(Page.LOOK, null) })
        c.trashFirst -> RowSurface(shape, highlight = flash) {
            RowContent(card.title, null, icon = icon)
        }
        c.openTrash -> NavRow(card.title, card.summary, shape, onClick = { ctx.actions.openRoute?.invoke(TRASH_ROUTE) }, icon = icon, highlight = flash)
        c.freeUpSpace -> NavRow(card.title, card.summary, shape, onClick = { ctx.actions.openRoute?.invoke(CLEANUP_ROUTE) }, icon = icon, highlight = flash)
        c.mediaManagement -> MediaManagementRow(ctx.manage, shape, flash, icon, ctx.actions.openManageMedia)
        c.internetUse -> InternetCard(ctx.facts.requested, ctx.actions.openAppInfo)
        c.allowDownloads -> AllowDownloadsRow(shape, flash, icon)
        c.downloadOnMobile -> DownloadOnMobileRow(shape, flash, icon)
        c.downloadedModels -> DownloadedModelsRows(flash)
        c.permissions -> PermissionRows(ctx, flash)
        c.onDevice -> OnDeviceRows(ctx, flash)
        c.privateFolders -> PrivateFoldersRows(ctx, flash, onOpenVault = ctx.actions.openRoute?.let { open -> { open("vault") } }) // statsblur
        c.clearRecentSearches -> ClearSearchesRow(ctx.recentSearches, shape, flash, ctx.actions.clearSearches)
        c.rebuildIndex -> RebuildIndexRow(ctx.indexStatus, shape, flash, ctx.actions.rebuildIndex)
        c.backup -> BackupButtons(flash, ctx.fileWork, ctx.actions.saveFile, ctx.actions.restoreFile)
        c.resetAll -> ResetAllButton(flash, ctx.actions.resetAll)
        // The icon the launcher entry gets: the App icon setting and the PHONE's theme, as MainActivity reads them.
        c.about -> AboutCard(ctx.facts, shape, flash, AppIconPolicy.target(ctx.settings.appIcon, isSystemInDarkTheme()))
        c.takeTour -> TakeTourRow(ctx.settings, shape, flash, onStart = { ctx.actions.startTour?.invoke() })
        c.licences -> LicencesLink(shape, flash, onOpen = { ctx.actions.openPage(Page.LICENCES, null) })
        c.licenceTexts -> LicenceTexts(flash)
        c.smartAbout -> SmartAboutCard(ctx, shape, flash)
        c.smartModels -> SmartModelsRow(ctx, shape, flash)
        c.smartIndex -> SmartIndexRow(ctx, shape, flash)
        c.liveTextAbout -> LiveTextAboutCard(ctx, shape, flash)
        c.liveTextIndexCard -> LiveTextIndexRow(ctx, shape, flash)
        c.liveTextModel -> LiveTextModelRow(ctx, shape, flash)
        c.logFile -> LogFileRow(shape, flash)
    }
}

/** Where "Open Trash" and "Free up space" go (routes of design 4.3). */
const val TRASH_ROUTE = "collection/TRASH"
const val CLEANUP_ROUTE = "cleanup"

@Composable
private fun LookLink(onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = Spacing.xs, top = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "App look controls the tile size, shape and headers.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onOpen) {
            Text(dotCase("App look"))
            Chevron()
        }
    }
}

@Composable
private fun MediaManagementRow(status: ManageStatus, shape: Shape, flash: Boolean, icon: ImageVector?, onOpen: () -> Unit) {
    val state = when (status) {
        ManageStatus.ALLOWED -> "On"
        ManageStatus.NOT_ALLOWED -> "Off"
        ManageStatus.UNSUPPORTED -> "Needs Android 12"
    }
    val why = when (status) {
        ManageStatus.ALLOWED -> "Moves to Trash and edits happen without a prompt for every photo"
        ManageStatus.NOT_ALLOWED -> "Android asks you to confirm each move to Trash and each edit"
        ManageStatus.UNSUPPORTED -> "This Android version asks you to confirm each change instead"
    }
    if (status == ManageStatus.UNSUPPORTED) {
        RowSurface(shape, highlight = flash) {
            RowContent("Media management", why, icon = icon) {
                Text(state, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        NavRow("Media management", why, shape, onClick = onOpen, icon = icon, trailingText = state, highlight = flash)
    }
}

/**
 * The accent swatches (design 5.40): 48 dp circles in the order Persimmon first, each with its name under it; the
 * selected one has a check and a 3 dp `onSurface` ring. Dimmed while wallpaper colours are on.
 */
@Composable
private fun AccentRow(setting: IntSetting, s: AppSettings, env: RowEnv, shape: Shape) {
    val dark = isAppDark(s)
    val colours = remember(dark) { SettingsRegistry.accentNames.indices.map { accentScheme(it, dark) } }
    RowSurface(shape, highlight = env.highlight) {
        Column(Modifier.padding(vertical = Spacing.listItemVertical)) {
            Column(Modifier.padding(horizontal = Spacing.listItemHorizontal).alpha(enabledAlpha(env.enabled)).animateContentSize(LocalMotion.current.spatial())) {
                Text(setting.title, style = MaterialTheme.typography.bodyLarge)
                RollingText(env.supporting(setting.label(s)).orEmpty(), MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant, maxLines = Int.MAX_VALUE)
            }
            // Wraps to a second row when the seven swatches do not fit (a narrow phone, large text), so none is cut by the card edge.
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .padding(horizontal = Spacing.s, vertical = Spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                for (i in SettingsRegistry.accentOrder) {
                    Swatch(
                        name = SettingsRegistry.accentNames[i],
                        colour = Color(colours[i].primary),
                        check = Color(colours[i].onPrimary),
                        selected = s.accent == i,
                        enabled = env.enabled,
                    ) { env.onChange(SettingsIndex.change(setting, i)) }
                }
            }
        }
    }
}

@Composable
private fun Swatch(name: String, colour: Color, check: Color, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val c = MaterialTheme.colorScheme
    val inset by animateDpAsState(if (selected) SettingsDimens.ring * 2 else 0.dp, motion.spatialFast(), label = "swatch")
    // The ring fades in around the new swatch and out of the old one, so the choice never hard-cuts.
    val ring by animateColorAsState(if (selected) c.onSurface else c.onSurface.copy(alpha = 0f), motion.effects(), label = "swatchRing")
    val label by animateColorAsState(if (selected) c.onSurface else c.onSurfaceVariant, motion.effects(), label = "swatchLabel")
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .widthIn(min = Spacing.touchTarget + Spacing.s)
            .pressScale(interaction, PRESS_SCALE_KEY)
            .selectable(selected = selected, enabled = enabled, interactionSource = interaction, indication = ripple(bounded = false), role = Role.RadioButton, onClick = onClick)
            .padding(vertical = Spacing.xs)
            .alpha(enabledAlpha(enabled))
            .semantics(mergeDescendants = true) { contentDescription = name },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(Spacing.touchTarget)
                .border(SettingsDimens.ring, ring, CircleShape)
                // The spring can overshoot past zero on the way out.
                .padding(inset.coerceAtLeast(0.dp))
                .background(colour, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // Qualified: the swatch's Column scope would otherwise pick the column variant.
            androidx.compose.animation.AnimatedVisibility(
                selected,
                enter = scaleIn(motion.spatialFast(), initialScale = 0.5f) + fadeIn(motion.effects()),
                exit = scaleOut(motion.spatialFast(), targetScale = 0.5f) + fadeOut(motion.effects()),
            ) { Icon(Icons.Filled.Check, contentDescription = null, tint = check) }
        }
        Text(
            name,
            style = MaterialTheme.typography.labelSmall,
            color = label,
            maxLines = 1,
            overflow = TextOverflow.Visible,
            modifier = Modifier.padding(top = Spacing.xs),
        )
    }
}

/** The live sample under Text size: what text will look like at the size being dragged to. */
@Composable
private fun TextSample(draft: Int, current: Int) {
    val base = MaterialTheme.typography.bodyLarge
    Text(
        "Text will look like this.",
        style = base.copy(fontSize = base.fontSize * (draft.toFloat() / current), lineHeight = base.lineHeight * (draft.toFloat() / current)),
        modifier = Modifier.padding(bottom = Spacing.xs),
    )
}

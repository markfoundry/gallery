package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import com.markfoundry.gallery.settings.TabNames
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.TabTitle
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.domain.ToolStatus
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.components.OnTabReselected
import com.markfoundry.gallery.ui.components.SettingsButton
import com.markfoundry.gallery.ui.components.Tool
import com.markfoundry.gallery.ui.components.ToolCard
import com.markfoundry.gallery.ui.tags.TagText
import com.markfoundry.gallery.ui.tags.rememberTagLibrary
import com.markfoundry.gallery.ui.components.ToolGroup
import com.markfoundry.gallery.ui.components.dot.dotBarHairline
import com.markfoundry.gallery.ui.components.dot.scrolledBarColor
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.PrivateRevealRow
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.tour.TourTarget
import com.markfoundry.gallery.ui.tour.tourTarget
import com.markfoundry.gallery.ui.audio.AudioLibraryRow // formats
import com.markfoundry.gallery.ui.audio.rememberAudioSummary // formats
import com.markfoundry.gallery.ui.map.MapLibraryCard // worldmap
import com.markfoundry.gallery.ui.map.rememberMapData // worldmap
import com.markfoundry.gallery.ui.drives.rememberDrivesSummary // usbbackup

/**
 * Status lines the shell can give the tool cards, from areas the Utilities tab does not read itself: People's count or
 * scan progress ("8 people", "Scanning 40%") and Cleanup's total ("6.2 GB found"). Null leaves the line out.
 */
data class UtilityToolStatus(val people: String? = null, val cleanup: String? = null)

/**
 * The Utilities tab (layout A; the Library tab of design 5.16 without its albums, which moved under the photos): the
 * tool cards (People, Vault, Cleanup, Trash, Tags, Stats, Drives, Back up), the row for blurred folders while there are
 * some, the Map row and the Audio row. Content scrolls under the floating bar. [onOpenRoute] opens another area's
 * screen by its [Route]; [onOpenCollection] opens the Trash.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UtilitiesTab(
    vm: LibraryViewModel,
    onOpenCollection: (CollectionKind) -> Unit,
    onOpenRoute: (route: String) -> Unit = {},
    toolStatus: UtilityToolStatus = UtilityToolStatus(),
) {
    val all by vm.items.collectAsStateWithLifecycle()
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val peopleOn = rememberPeopleOn()
    val vaultSetUp = rememberVaultSetUp()
    val audio = rememberAudioSummary() // formats
    val mapData = rememberMapData(vm, read = false) // worldmap: the Map row's line and preview; the scan starts on the Map screen
    val tagCount = rememberTagLibrary().tags.size // tags
    val drives = rememberDrivesSummary(all) // usbbackup

    val tokens = LocalLookTokens.current
    val snackbar = remember { SnackbarHostState() }
    val list = rememberLazyListState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    OnTabReselected(Route.ALBUMS) {
        list.animateScrollToItem(0)
        scroll.state.heightOffset = 0f
    }

    val notify = rememberAlbumNotify(snackbar)
    // statsblur: showing the blurred folders for this session leans on the Vault's lock when there is one.
    val revealGate = rememberRevealGate(onOpenVault = { onOpenRoute(Route.VAULT) }, say = { notify(it, null) })
    val privateFolders = PrivateBlur.current

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            LargeTopAppBar(
                windowInsets = topBarInsets(),
                title = { TabTitle(TabNames.UTILITIES) },
                actions = { SettingsButton() },
                collapsedHeight = tokens.topBarHeight,
                expandedHeight = tokens.topBarHeight + OrganizeSizes.largeTitleExtra,
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = scrolledBarColor(MaterialTheme.colorScheme.surfaceContainer),
                ),
                modifier = Modifier.dotBarHairline { scroll.state.overlappedFraction },
            )
        },
    ) { padding ->
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.screenMargin,
                end = Spacing.screenMargin,
                top = padding.calculateTopPadding() + Spacing.xs,
                bottom = barClearance() + Spacing.m,
            ),
            verticalArrangement = Arrangement.spacedBy(OrganizeSizes.albumRowGap),
        ) {
            line("tools") {
                Tools(
                    people = ToolStatus.people(peopleOn, toolStatus.people),
                    vault = ToolStatus.vault(vaultSetUp),
                    cleanup = toolStatus.cleanup,
                    trash = ToolStatus.trash(trashed.size),
                    onPeople = { onOpenRoute(if (peopleOn == true) Route.PEOPLE else Route.PEOPLE_CONSENT) },
                    onVault = { onOpenRoute(if (vaultSetUp == false) Route.VAULT_SETUP else Route.VAULT) },
                    onCleanup = { onOpenRoute(Route.CLEANUP) },
                    onTrash = { onOpenCollection(CollectionKind.TRASH) },
                    tags = TagText.libraryStatus(tagCount), // tags
                    onTags = { onOpenRoute(Route.TAGS) },
                    onStats = { onOpenRoute(Route.STATS) }, // statsblur
                    drives = drives.drives, // usbbackup
                    backup = drives.backup,
                    onDrives = { onOpenRoute(Route.DRIVES) },
                    onBackup = { onOpenRoute(Route.BACKUP) },
                )
            }
            // statsblur: only while some folder is blurred.
            if (privateFolders.any) line("private") {
                PrivateRevealRow(
                    privateFolders,
                    onShow = { revealGate.request { PrivateBlur.global.reveal(true) } },
                    onHide = { PrivateBlur.global.reveal(false) },
                    modifier = Modifier.padding(top = Spacing.s),
                )
            }
            line("map") { MapLibraryCard(mapData, onOpen = { onOpenRoute(Route.MAP) }, Modifier.padding(top = Spacing.s)) } // worldmap
            // formats: Utilities > Audio, a list rather than tiles; gone when the phone has no audio.
            if (audio.visible) line("audio") { AudioLibraryRow(audio, onOpen = { onOpenRoute(Route.AUDIO) }, Modifier.padding(top = Spacing.s)) }
        }
    }
}

private fun LazyListScope.line(key: String, content: @Composable () -> Unit) =
    item(key = key, contentType = key) { Box(itemMotion()) { content() } }

/**
 * People, Vault, Cleanup and Trash in a 2 x 2 grid, 8 dp apart (design 5.16), then Tags and Stats, Drives and Back up.
 * Each card is one button.
 */
@Composable
private fun Tools(
    people: String?,
    vault: String?,
    cleanup: String?,
    trash: String,
    onPeople: () -> Unit,
    onVault: () -> Unit,
    onCleanup: () -> Unit,
    onTrash: () -> Unit,
    tags: String,
    onTags: () -> Unit,
    onStats: () -> Unit, // statsblur
    drives: String, // usbbackup: "Drives" and "Back up", a third row of two cards
    backup: String,
    onDrives: () -> Unit,
    onBackup: () -> Unit,
) {
    // Dot style: one outlined group of rows instead of the 2 x 2 grid (DESIGN-DOT 5).
    if (LocalUiStyle.current.isDot) {
        val tools = listOf(
            Tool(Icons.Outlined.Face, "People", people, onPeople),
            Tool(Icons.Outlined.Lock, "Vault", vault, onVault, target = TourTarget.VAULT_TOOL),
            Tool(Icons.Outlined.CleaningServices, "Cleanup", cleanup, onCleanup),
            Tool(Icons.Outlined.Delete, "Trash", trash, onTrash),
            Tool(Icons.Outlined.Sell, "Tags", tags, onTags), // tags
            Tool(Icons.Outlined.QueryStats, "Stats", null, onStats), // statsblur
            Tool(Icons.Outlined.Usb, "Drives", drives, onDrives), // usbbackup
            Tool(Icons.Outlined.Backup, "Back up", backup, onBackup),
        )
        ToolGroup(tools, Modifier.hiddenHeading("Tools"))
        return
    }
    Column(Modifier.hiddenHeading("Tools"), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.Face, "People", onPeople, Modifier.weight(1f).fillMaxHeight(), status = people)
            ToolCard(Icons.Outlined.Lock, "Vault", onVault, Modifier.weight(1f).fillMaxHeight().tourTarget(TourTarget.VAULT_TOOL), status = vault)
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.CleaningServices, "Cleanup", onCleanup, Modifier.weight(1f).fillMaxHeight(), status = cleanup)
            ToolCard(Icons.Outlined.Delete, "Trash", onTrash, Modifier.weight(1f).fillMaxHeight(), status = trash)
        }
        // tags + statsblur: one row of two cards under the four.
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.Sell, "Tags", onTags, Modifier.weight(1f).fillMaxHeight(), status = tags)
            ToolCard(Icons.Outlined.QueryStats, "Stats", onStats, Modifier.weight(1f).fillMaxHeight())
        }
        // usbbackup: a row of two more under them.
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.Usb, "Drives", onDrives, Modifier.weight(1f).fillMaxHeight(), status = drives)
            ToolCard(Icons.Outlined.Backup, "Back up", onBackup, Modifier.weight(1f).fillMaxHeight(), status = backup)
        }
    }
}

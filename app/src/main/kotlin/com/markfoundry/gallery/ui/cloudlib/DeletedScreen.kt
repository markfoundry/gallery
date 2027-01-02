package com.markfoundry.gallery.ui.cloudlib

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.markfoundry.gallery.backup.cloud.removal.CloudDeletes
import com.markfoundry.gallery.backup.cloud.removal.HeldItem
import com.markfoundry.gallery.backup.cloud.removal.HeldList
import com.markfoundry.gallery.backup.cloud.removal.folderPrint
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.LocalBarClearance
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.TileSource
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.privacy.BlurredViewerPage
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.RevealWords
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.vault.android.VaultSecureWindow
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import kotlinx.coroutines.launch

/**
 * "Deleted from cloud" as a grid: what waits out its hold, each with its thumbnail and days left. Select as in the library, then Put back or
 * Erase now over the selection; a tap shows one larger, with the same actions. "Erase all" is Select all then Erase now. Every tap saves a
 * request on this phone and says so; nothing is sent from here. [loader] is the library's own (kept thumbnails first, never an original).
 */
@Composable
internal fun DeletedScreen(deletes: CloudDeletes, loader: ImageLoader, rows: LibraryRows, settings: AppSettings, openVault: (() -> Unit)?, onClose: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val state by deletes.state.collectAsStateWithLifecycle()
    var again by remember { mutableIntStateOf(0) }
    // Read again after a tap, a run, and a fresh list of the library ([rows]).
    val list by produceState<HeldList?>(null, deletes, again, state, rows) { value = deletes.held() }
    val items = list?.items.orEmpty()
    val cannotErase = list?.cannotErase == true
    val selection = rememberSelectionState()
    var selectMode by remember { mutableStateOf(false) }
    // The item shown larger, by id and saved: a trip to the Vault's lock screen to reveal it comes back to it.
    var previewedId by rememberSaveable { mutableStateOf<String?>(null) }
    val previewed = items.firstOrNull { it.id == previewedId }
    // The items an erase is being confirmed for, as the list showed them at the tap.
    var erasing by remember { mutableStateOf<List<HeldItem>?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    // Every put back and back up again saves through this: one at a time, and never cut from its answer.
    val one = remember { OneAsk() }
    val marks = PrivateBlur.current.keys
    val marked = remember(marks) { marks.mapTo(HashSet(), ::folderPrint) }
    // "Show all": every tile sharp behind the Vault's lock, until the app leaves the screen. Nothing sharp of a private one is kept in memory.
    var shownAt by remember { mutableStateOf<Int?>(null) }
    val revealed = DeletedGrid.revealed(shownAt, PrivateBlur.global.backgrounds)
    val context = LocalContext.current
    val gate = rememberRevealGate(openVault) { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    val anyBlurred = items.any { DeletedGrid.private(it, marked) }
    if (revealed && anyBlurred) VaultSecureWindow()
    // Only a list that is known says what left it: until it is read, nothing is dropped.
    LaunchedEffect(list) {
        if (list?.known != true) return@LaunchedEffect
        selection.set(DeletedGrid.kept(selection.ids, items))
        if (previewed == null) previewedId = null
    }
    val done = { text: String ->
        said = text
        selection.clear()
        selectMode = false
        again++
    }
    val putBack = { chosen: List<HeldItem> ->
        scope.launch { one.ask({ deletes.putBack(chosen) }) { done(DeleteText.asked(it, DeleteText.askedPutBack(chosen.size, locale), locale)) } }
        Unit
    }
    BackHandler {
        when (DeletedGrid.back(selection.active, selectMode)) {
            DeletedGrid.Back.CLEAR -> selection.clear()
            DeletedGrid.Back.STOP_SELECTING -> selectMode = false
            DeletedGrid.Back.CLOSE -> onClose()
        }
    }

    val scheme = MaterialTheme.colorScheme
    val paper = scheme.surfaceContainerHigh.toArgb()
    val ink = scheme.onSurfaceVariant.toArgb()
    val now = remember(list) { System.currentTimeMillis() }
    val page = remember(list, now, state, locale) { list?.let { HeldPage.of(it, now, state, locale = locale) } }
    val tiles = remember(items) { items.map(DeletedGrid::tile) }
    val byTile = remember(items) { items.associateBy { CloudTiles.tileId(it.id) } }
    val source = remember(byTile, loader, paper, ink, now, cannotErase, page, revealed, marked) {
        val labels = page?.rows.orEmpty().associate { CloudTiles.tileId(it.item.id) to it.label }
        TileSource(
            image = { tile, px ->
                val item = byTile[tile.id]
                if (item == null) {
                    data(null)
                } else {
                    val thumb = DeletedGrid.thumb(item, px, paper, ink, days = DeletedGrid.days(item, now, cannotErase), revealed = revealed, marked = marked)
                    val keep = !revealed || !DeletedGrid.private(item, marked)
                    data(thumb).memoryCacheKey(thumb.cacheKey).diskCachePolicy(CachePolicy.DISABLED)
                        .memoryCachePolicy(if (keep) CachePolicy.ENABLED else CachePolicy.DISABLED)
                }
            },
            describe = { labels[it.id].orEmpty() },
            loader = loader,
        )
    }

    val toolbarKey = remember { Any() }
    BarToolbar(toolbarKey, visible = selection.active) {
        val chosen = DeletedGrid.chosen(items, selection.ids)
        val back = DeletedGrid.toPutBack(chosen)
        val gone = DeletedGrid.toErase(chosen)
        SelectionToolbar(
            primary = ToolbarAction("${DeleteText.PUT_BACK} (${back.size})", Icons.Outlined.RestoreFromTrash, { putBack(back) }, enabled = back.isNotEmpty() && !one.busy),
            actions = listOf(
                ToolbarAction("${DeleteText.ERASE_NOW} (${gone.size})", Icons.Outlined.DeleteForever, { erasing = gone }, enabled = gone.isNotEmpty(), destructive = true),
            ),
        )
    }

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize()) {
        BarOrSelection(selection, tiles) {
            PushedTopBar(
                title = DeleteText.HELD_TITLE,
                onBack = onClose,
                scroll = scroll,
                actions = {
                    if (anyBlurred && !revealed) {
                        TextButton(onClick = { gate.request(SHOW_WORDS) { shownAt = PrivateBlur.global.backgrounds } }) { Text(dotCase(DeleteText.SHOW_ALL)) }
                    }
                    TextButton(onClick = { selectMode = !selectMode }, enabled = tiles.isNotEmpty()) {
                        Text(dotCase(if (selectMode) CloudLibraryText.CANCEL else CloudLibraryText.SELECT))
                    }
                },
            )
        }
        if (page == null) {
            Row(Modifier.padding(Spacing.screenMargin), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                CircularProgressIndicator()
                Text(DeleteText.LOADING, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            val words = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.xs)
            Text(page.message ?: page.top, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = words)
            page.banner?.let { Banner(it, modifier = words, tone = BannerTone.WARNING) }
            said?.let { Banner(it, modifier = words, tone = BannerTone.NEUTRAL, live = true) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tiles.isNotEmpty()) {
                MediaGrid(
                    items = tiles,
                    settings = settings,
                    onOpen = { i ->
                        val tile = tiles.getOrNull(i) ?: return@MediaGrid
                        if (selectMode || selection.active) selection.toggle(tile.id) else previewedId = byTile[tile.id]?.id
                    },
                    selection = selection,
                    contentPadding = PaddingValues(),
                    grouped = false,
                    showFavoriteBadge = false,
                    tileSource = source,
                    modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
                )
            }
        }
        Spacer(Modifier.height(LocalBarClearance.current))
    }

    previewed?.let { item ->
        DeletedPreview(
            item, loader, page?.rows?.firstOrNull { it.item.id == item.id }, openVault, marked, revealed,
            onDismiss = { previewedId = null },
            onPutBack = {
                previewedId = null
                putBack(listOf(item))
            },
            onErase = {
                previewedId = null
                erasing = listOf(item)
            },
            onAgain = {
                previewedId = null
                scope.launch { one.ask({ deletes.backUpAgain(item) }) { saved -> done(if (saved) DeleteText.ASKED_AGAIN else DeleteText.NOT_ASKED) } }
            },
        )
    }
    erasing?.let { chosen ->
        EraseSheet(
            deletes, chosen, cannotErase,
            pictures = {
                Row(Modifier.padding(top = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    for (item in chosen.take(CONFIRM_PICTURES)) {
                        val request = thumbRequest(DeletedGrid.thumb(item, CONFIRM_PX, paper, ink, marked = marked), keep = true)
                        AsyncImage(model = request, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(CONFIRM_SIZE))
                    }
                }
            },
            onDismiss = { erasing = null },
            onAsked = { text ->
                erasing = null
                done(text)
            },
        )
    }
}

@Composable
private fun thumbRequest(thumb: CloudThumb, keep: Boolean): ImageRequest {
    val context = LocalContext.current
    return remember(thumb, keep) {
        ImageRequest.Builder(context).data(thumb).memoryCacheKey(thumb.cacheKey).diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(if (keep) CachePolicy.ENABLED else CachePolicy.DISABLED).build()
    }
}

/**
 * One deleted item larger, with what can be done for it. A private item, or one this phone does not know about, is blurred until the Vault's
 * lock agrees, and its sharp thumbnail is never kept in memory.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DeletedPreview(
    item: HeldItem,
    loader: ImageLoader,
    row: HeldRow?,
    openVault: (() -> Unit)?,
    marked: Set<String>,
    // "Show all" was granted: the lock is not asked again here.
    allShown: Boolean,
    onDismiss: () -> Unit,
    onPutBack: () -> Unit,
    onErase: () -> Unit,
    onAgain: () -> Unit,
) {
    val context = LocalContext.current
    val veil = rememberCloudVeil(enabled = true, openedId = null)
    val gate = rememberRevealGate(openVault) { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    val secure = DeletedGrid.private(item, marked)
    val covered = !allShown && veil.covers(item.id, secure)
    val scheme = MaterialTheme.colorScheme
    val thumb = DeletedGrid.thumb(item, PREVIEW_PX, scheme.surfaceContainerHigh.toArgb(), scheme.onSurfaceVariant.toArgb(), revealed = !covered, marked = marked)
    val request = thumbRequest(thumb, keep = !secure)
    if (secure) VaultSecureWindow()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        properties = androidx.compose.material3.ModalBottomSheetProperties(securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            val picture: @Composable (Modifier) -> Unit = { m ->
                AsyncImage(model = request, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Fit, modifier = m)
            }
            Box(Modifier.fillMaxWidth().aspectRatio(PREVIEW_ASPECT)) {
                if (covered) {
                    BlurredViewerPage(DeletedGrid.tile(item), onReveal = { gate.request(RevealWords.one(item.isVideo == true)) { veil.reveal(item.id) } }, picture = picture)
                } else {
                    picture(Modifier.fillMaxSize())
                }
            }
            item.dateTakenMs?.takeIf { it > 0 }?.let { Text(CloudViewerText.title(it), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = Spacing.sm)) }
            if (row != null) Text(row.label, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
            FlowRow(Modifier.fillMaxWidth().padding(top = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (item.canPutBack) TextButton(onClick = onPutBack) { Text(dotCase(DeleteText.PUT_BACK)) }
                if (item.canEraseNow) TextButton(onClick = onErase) { Text(dotCase(DeleteText.ERASE_NOW), color = scheme.error) }
                if (item.canBackUpAgain) TextButton(onClick = onAgain) { Text(dotCase(DeleteText.BACK_UP_AGAIN)) }
                TextButton(onClick = onDismiss) { Text(dotCase(DeleteText.CLOSE)) }
            }
        }
    }
}

private val SHOW_WORDS = RevealWords("Show deleted items", "Unlock the Vault first to show deleted items")
private const val PREVIEW_PX = 512
private const val PREVIEW_ASPECT = 1f
private const val CONFIRM_PICTURES = 4
private const val CONFIRM_PX = 192
private val CONFIRM_SIZE = Spacing.touchTarget + Spacing.l

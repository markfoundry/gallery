package com.markfoundry.gallery.ui.albums

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.VirtualAlbum
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.TrashUndo
import com.markfoundry.gallery.ui.privacy.RevealGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Says a line on [snackbar], replacing the one it shows; with an undo it stays longer and offers Undo. */
typealias AlbumNotify = (message: String, undo: (() -> Unit)?) -> Unit

/** [AlbumNotify] on [snackbar], for a screen with album tiles. */
@Composable
internal fun rememberAlbumNotify(snackbar: SnackbarHostState): AlbumNotify {
    val scope = rememberCoroutineScope()
    return remember(snackbar, scope) {
        { message, undo ->
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar(message, actionLabel = undo?.let { "Undo" }, duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed) undo?.invoke()
            }
        }
    }
}

/**
 * Shows the notices of a screen that closed after hiding or deleting an album (its own screen), with their Undo.
 * Every screen an album opens from collects them: the Photos tab and All albums.
 */
@Composable
internal fun ShowOrganizeNotices(notify: AlbumNotify) {
    val latest by rememberUpdatedState(notify)
    val notice by OrganizeNotices.flow.collectAsStateWithLifecycle()
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        OrganizeNotices.consumed(n)
        latest(n.message, n.action)
    }
}

/**
 * The options half-sheet of the album whose tile was long-pressed ([key]; null shows nothing), wherever album tiles
 * are (the Photos tab's Albums and Collections rows, All albums): one place builds it, so every tile offers the same
 * rows. It reads the albums only while a sheet is open. Hiding, moving to Trash and deleting say so through [notify]
 * with Undo; [trashUndo] and [revealGate] belong to the screen, so they outlive the sheet.
 */
@Composable
internal fun AlbumOptionsHost(
    key: String?,
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    trashUndo: TrashUndo,
    revealGate: RevealGate,
    notify: AlbumNotify,
    onDismiss: () -> Unit,
) {
    if (key == null) return
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val folders by vm.albums.collectAsStateWithLifecycle()
    val hub = LocalAlbumHub.current
    val own by (hub?.store?.flow ?: remember { MutableStateFlow(VirtualAlbums()) }).collectAsStateWithLifecycle()
    val mine = hub?.mine.orEmpty()
    val albums = remember(folders, mine) { folders + mine }
    val album = albums.firstOrNull { it.key == key } ?: return
    val ownAlbum = own.byKey(album.key)
    AlbumOptionsSheet(
        album = album,
        prefs = prefs,
        advanced = settings.settingsAdvanced,
        onDismiss = onDismiss,
        onChange = store::update,
        onHidden = { before ->
            notify("${before.nameOf(album)} is hidden", { store.update { it.restore(album.key, before) } })
        },
        onTrashAll = {
            actions.trash(album.items)
            trashUndo.onTrashed(album.items)
        },
        revealGate = revealGate,
        onMoveToVault = hub?.let { h -> { h.moveToVault(album.items, prefs.nameOf(album), album.virtual) } },
        own = if (hub != null && ownAlbum != null) ownAlbumOptions(hub, ownAlbum, own, notify) else null,
        onMerge = hub?.takeIf { MergeTargets.offered(album, albums) }?.let { h -> { h.mergeAlbum(album) } },
    )
}

/** The options sheet's actions for an album the user made; deleting it says so with Undo through [notify]. */
private fun ownAlbumOptions(hub: AlbumHub, album: VirtualAlbum, all: VirtualAlbums, notify: AlbumNotify) = OwnAlbumOptions(
    createdMs = album.createdMs,
    nameProblem = { VirtualAlbums.nameProblem(it, all, exceptKey = album.key) },
    rename = { hub.rename(album.key, it) },
    autoCover = album.coverId?.let { { hub.setCover(album.key, null) } },
    delete = {
        val gone = hub.delete(album.key)
        if (gone != null) notify("Deleted ${album.name}") { hub.restore(gone) }
    },
)

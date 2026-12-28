package com.markfoundry.gallery.ui.albums

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.actions.ActionEngine
import com.markfoundry.gallery.actions.ActionStatus
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumAdd
import com.markfoundry.gallery.domain.AlbumMember
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.RecentlyDeleted
import com.markfoundry.gallery.domain.VirtualAlbum
import com.markfoundry.gallery.domain.VirtualAlbums
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the hub's sheets and dialogs are asking about. */
internal sealed interface AlbumAsk {
    data class Pick(val items: List<MediaItem>, val onDone: () -> Unit) : AlbumAsk
    data class NewAlbum(val items: List<MediaItem>, val onDone: () -> Unit) : AlbumAsk
    data class Folder(val items: List<MediaItem>, val move: Boolean, val onDone: () -> Unit) : AlbumAsk
    data class NewFolder(val items: List<MediaItem>, val move: Boolean, val onDone: () -> Unit) : AlbumAsk
    data class Vault(val items: List<MediaItem>, val from: String?, val virtual: Boolean) : AlbumAsk
}

/** A deleted album of the user's own and what Undo needs to put it back as it was. */
data class DeletedAlbum(val album: VirtualAlbum, val index: Int, val prefsBefore: AlbumPrefs)

/**
 * The albums the user makes, for every screen (one per shell, read through [LocalAlbumHub]):
 * - [mine]: those albums as the Library shows them (members in the library, newest first), kept up to date off the
 *   main thread whenever the library or the albums change;
 * - the changes screens make to them (create, add, remove, rename, cover, delete), each with what its Undo needs;
 * - "Add to album", "Move to folder", "Copy to folder" and the album-level "Move to Vault": their sheets and
 *   dialogs ([AlbumHubSheets]), the writes (through [MediaActions]) and the snackbars (the shell's host, so they show
 *   over any screen).
 * Deleting an album or taking a photo out of one never touches a file.
 */
@Stable
class AlbumHub internal constructor(
    internal val store: JsonFileState<VirtualAlbums>,
    internal val prefs: JsonFileState<AlbumPrefs>,
    private val scope: CoroutineScope,
    private val actions: () -> MediaActions,
    internal val messages: SnackbarHostState,
    private val recentlyDeleted: RecentlyDeleted = OrganizeStores.recentlyDeleted,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /** The user's albums as shown; null until first worked out. */
    var mine: List<Album>? by mutableStateOf(null)
        internal set

    internal var ask: AlbumAsk? by mutableStateOf(null)

    /** "Add to album" for [items]: the picker, then [onDone] once they were added (the selection ends). */
    fun addToAlbum(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isNotEmpty()) ask = AlbumAsk.Pick(items, onDone)
    }

    /** "New album" from the Library tab: the name dialog, and an album with nothing in it yet (core-20). */
    fun newAlbum() {
        ask = AlbumAsk.NewAlbum(emptyList()) {}
    }

    fun moveToFolder(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isNotEmpty()) ask = AlbumAsk.Folder(items, move = true, onDone)
    }

    fun copyToFolder(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isNotEmpty()) ask = AlbumAsk.Folder(items, move = false, onDone)
    }

    /** A whole album into the Vault, after a confirm that counts what moves ([from]: the album's name). */
    fun moveToVault(items: List<MediaItem>, from: String? = null, virtual: Boolean = false) {
        if (items.isNotEmpty()) ask = AlbumAsk.Vault(items, from, virtual)
    }

    fun create(name: String, items: List<MediaItem>): AlbumAdd = change { it.create(newId(), name, items, now()) }

    fun add(key: String, items: List<MediaItem>): AlbumAdd = change { it.add(key, items, now()) }

    /** Undo of [create] or [add]. An album the add made goes too once empty, with anything kept for it. */
    fun undo(change: AlbumAdd) {
        store.update { it.undo(change) }
        if (change.created && store.flow.value.byKey(change.key) == null) prefs.update { it.forget(change.key) }
    }

    fun remove(key: String, ids: Collection<Long>): List<AlbumMember> = change { it.remove(key, ids) }

    fun putBack(key: String, members: List<AlbumMember>) = store.update { it.putBack(key, members) }

    fun rename(key: String, name: String) = store.update { it.rename(key, name) }

    fun setCover(key: String, mediaId: Long?) = store.update { it.setCover(key, mediaId) }

    /** Deletes the album (never its photos) and drops its pin, row card, hiding and view. */
    fun delete(key: String): DeletedAlbum? {
        val before = prefs.flow.value
        var index = -1
        val album = change { s ->
            index = s.albums.indexOfFirst { it.key == key }
            s.delete(key)
        } ?: return null
        prefs.update { it.forget(key) }
        return DeletedAlbum(album, index, before)
    }

    fun restore(deleted: DeletedAlbum) {
        store.update { it.restore(deleted.album, deleted.index) }
        prefs.update { it.unforget(deleted.album.key, deleted.prefsBefore) }
    }

    /** Runs [op] on the store inside its lock and hands back what it said. */
    private fun <R> change(op: (VirtualAlbums) -> Pair<VirtualAlbums, R>): R {
        var out: Any? = null
        store.update { s ->
            val (next, r) = op(s)
            out = r
            next
        }
        @Suppress("UNCHECKED_CAST")
        return out as R
    }

    /** A line in the shell's snackbar; with [action] it stays longer and runs [onAction] when tapped. */
    fun notify(message: String, action: String? = null, onAction: () -> Unit = {}) {
        scope.launch {
            messages.currentSnackbarData?.dismiss()
            val r = messages.showSnackbar(message, action, duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) onAction()
        }
    }

    /** After the picker added [change] to [name]: the count and Undo (design 5.6 asks for "View"; the brief, Undo). */
    internal fun announceAdd(change: AlbumAdd, name: String) {
        if (change.added.isEmpty() && change.created) {
            notify(AlbumText.created(name), UNDO) { undo(change) }
        } else if (change.added.isEmpty()) {
            notify(AlbumText.alreadyIn(name))
        } else {
            notify(AlbumText.added(change.added.size, name), UNDO) { undo(change) }
        }
    }

    /**
     * Moves or copies [items] into [path] (shown as [name]) through [MediaActions]: off the main thread, a line with
     * Cancel once it takes a while (design 5.6: over 50 items at once), then how it went.
     */
    internal fun transfer(items: List<MediaItem>, path: String, name: String, move: Boolean) {
        val stop = AtomicBoolean(false)
        val done = mutableIntStateOf(0)
        scope.launch {
            val live = launch {
                if (items.size <= ActionEngine.CHUNK) delay(ActionEngine.SHOW_AFTER_MS)
                // Not while the system dialog is still up: the first item moved says the work has started.
                snapshotFlow { done.intValue }.first { it > 0 }
                messages.currentSnackbarData?.dismiss()
                val visuals = object : SnackbarVisuals {
                    override val message: String get() = AlbumText.transferring(move, done.intValue, items.size, name)
                    override val actionLabel: String = CANCEL
                    override val withDismissAction: Boolean = false
                    override val duration: SnackbarDuration = SnackbarDuration.Indefinite
                }
                if (messages.showSnackbar(visuals) == SnackbarResult.ActionPerformed) stop.set(true)
            }
            val outcome = actions().transferAll(items, path, move, stop::get) { done.intValue = it }
            live.cancel()
            AlbumText.transfer(outcome, move, name)?.let { notify(it) }
        }
    }

    internal fun confirmVault(items: List<MediaItem>) = actions().moveToVault(items)

    /** Brings the albums in line with one full read of the library ([VirtualAlbums.reconcile]); writes only on a change. */
    internal fun reconcile(live: List<MediaItem>, trashed: List<MediaItem>) {
        val deleted = recentlyDeleted.ids()
        val t = now()
        val base = store.flow.value
        val next = base.reconcile(live, trashed, t, deleted) ?: return
        // Worked out outside the store's lock; only a change that landed meanwhile makes it run again inside.
        store.update { if (it === base) next else it.reconcile(live, trashed, t, deleted) ?: it }
        if (deleted.isEmpty()) return
        val members = store.flow.value.albums.flatMapTo(HashSet()) { a -> a.members.map { it.id } }
        recentlyDeleted.forget(deleted.filterNot { it in members })
    }

    internal companion object {
        const val UNDO = ActionStatus.UNDO
        const val CANCEL = ActionStatus.CANCEL

        /** Lets a reload settle (the library and Trash lists arrive one after the other) before reconciling. */
        const val RECONCILE_AFTER_MS = 800L
    }
}

/** The shell's [AlbumHub]; null in previews and tests (album actions are then left out). */
val LocalAlbumHub = staticCompositionLocalOf<AlbumHub?> { null }

/**
 * The shell's [AlbumHub]: works out the user's albums whenever the library or the albums change, and reconciles them
 * with each full read of the library (full access only: a partial view never forgets anything). [messages] is the
 * shell's snackbar host; [actions] the shell's [MediaActions] (it opens the Vault for Move to Vault).
 */
@Composable
fun rememberAlbumHub(vm: LibraryViewModel, actions: MediaActions, messages: SnackbarHostState): AlbumHub {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest = rememberUpdatedState(actions)
    val hub = remember(context, messages) {
        AlbumHub(OrganizeStores.virtualAlbums(context), OrganizeStores.albumPrefs(context), scope, { latest.value }, messages)
    }
    LaunchedEffect(hub, vm) {
        combine(hub.store.flow, vm.items) { albums, items -> albums to items }.collectLatest { (albums, items) ->
            hub.mine = withContext(Dispatchers.Default) { albums.resolve(items.orEmpty()) }
        }
    }
    LaunchedEffect(hub, vm) {
        combine(vm.confirmedItems, vm.trashed, vm.access) { live, bin, access -> Triple(live, bin, access) }.collectLatest { (live, bin, access) ->
            if (live == null || access != Access.FULL) return@collectLatest
            delay(AlbumHub.RECONCILE_AFTER_MS)
            withContext(Dispatchers.Default) { hub.reconcile(live, bin) }
        }
    }
    return hub
}

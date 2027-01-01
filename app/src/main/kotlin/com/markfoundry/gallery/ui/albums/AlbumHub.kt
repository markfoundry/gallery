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
import com.markfoundry.gallery.actions.FolderFiles
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.gallery.convert.AlbumIdJournal
import com.markfoundry.gallery.convert.AlbumRemap
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumAdd
import com.markfoundry.gallery.domain.AlbumMember
import com.markfoundry.gallery.domain.AlbumMerge
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.RecentlyDeleted
import com.markfoundry.gallery.domain.VirtualAlbum
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.freeup.FreeUpScheduler
import com.markfoundry.gallery.log.Log
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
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

    /** "Merge into another album" (b46): the picker for the album with key [source]. */
    data class MergePick(val source: String) : AlbumAsk

    /** The confirm of merging [source] into [target], as they were when picked. */
    data class MergeConfirm(val source: Album, val target: Album) : AlbumAsk
}

/**
 * A deleted album of the user's own and what Undo needs to put it back as it was; [idMark]: where the album id journal
 * stood, so a photo converted to HEIC meanwhile comes back as the HEIC.
 */
data class DeletedAlbum(val album: VirtualAlbum, val index: Int, val prefsBefore: AlbumPrefs, val idMark: Long)

/** A merge of two albums of the user's own and what Undo needs to put both back as they were ([idMark] as for [DeletedAlbum]). */
data class MergedAlbums(val change: AlbumMerge, val prefsBefore: AlbumPrefs, val idMark: Long)

/**
 * The albums the user makes, for every screen (one per shell, read through [LocalAlbumHub]):
 * - [mine]: those albums as the album screens show them (members in the library, newest first), kept up to date off the
 *   main thread whenever the library or the albums change;
 * - the changes screens make to them (create, add, remove, rename, cover, delete), each with what its Undo needs;
 * - "Add to album", "Move to folder", "Copy to folder" and the album-level "Move to Vault" and "Merge into another
 *   album": their sheets and dialogs ([AlbumHubSheets]), the writes (through [MediaActions]) and the snackbars (the
 *   shell's host, so they show over any screen).
 * Deleting an album or taking a photo out of one never touches a file.
 */
@Stable
class AlbumHub internal constructor(
    internal val store: JsonFileState<VirtualAlbums>,
    internal val prefs: JsonFileState<AlbumPrefs>,
    private val scope: CoroutineScope,
    private val actions: () -> MediaActions,
    internal val messages: SnackbarHostState,
    /** True while backup work is running in WorkManager (asked off the main thread): a folder merge is refused then. */
    private val backupWork: () -> Boolean,
    private val recentlyDeleted: RecentlyDeleted = OrganizeStores.recentlyDeleted,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** Moves and copies of many files: [actions] on the phone, a fake in tests. */
    private val files: () -> FolderFiles = actions,
    private val ids: AlbumIdJournal = AlbumIdJournal.shared,
    /** The backup's run lock: a folder merge holds it for the whole move, so no backup run starts meanwhile. */
    private val running: BackupRunning = BackupRunning.global,
) {
    /** The user's albums as shown; null until first worked out. */
    var mine: List<Album>? by mutableStateOf(null)
        internal set

    internal var ask: AlbumAsk? by mutableStateOf(null)

    /** "Add to album" for [items]: the picker, then [onDone] once they were added (the selection ends). */
    fun addToAlbum(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isNotEmpty()) ask = AlbumAsk.Pick(items, onDone)
    }

    /** "New album" from All albums: the name dialog, and an album with nothing in it yet (core-20). */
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
        // Before the write: a conversion recorded between the two would otherwise be missed by the Undo.
        val mark = ids.mark()
        var index = -1
        val album = change { s ->
            index = s.albums.indexOfFirst { it.key == key }
            s.delete(key)
        } ?: return null
        prefs.update { it.forget(key) }
        return DeletedAlbum(album, index, before, mark)
    }

    /** Undo of [delete], its photos as they are now ([AlbumIdJournal]); nothing, and says so, once that is not known. */
    fun restore(deleted: DeletedAlbum) {
        ids.since(deleted.idMark) { batches -> store.update { it.restore(AlbumRemap.apply(deleted.album, batches), deleted.index) } } ?: return tooLate()
        prefs.update { it.unforget(deleted.album.key, deleted.prefsBefore) }
    }

    /** "Merge into another album" from [source]'s options: the picker, then the confirm (b46). */
    fun mergeAlbum(source: Album) {
        ask = AlbumAsk.MergePick(source.key)
    }

    /**
     * Merges the album [from] into [into] ([VirtualAlbums.merge]) and drops the source's pin, row card, hiding and view;
     * the target keeps its own. Null when either is gone: nothing changed. A store that cannot be written (a newer
     * version's file) keeps the merge in memory only, so the source's prefs stay too.
     */
    fun merge(from: String, into: String): MergedAlbums? {
        val before = prefs.flow.value
        // Before the write: a conversion recorded between the two would otherwise be missed by the Undo (one recorded
        // between the mark and the write is applied twice, which changes nothing).
        val mark = ids.mark()
        val change = change { it.merge(from, into, now()) } ?: return null
        if (!store.readOnly) prefs.update { it.forget(from) }
        return MergedAlbums(change, before, mark)
    }

    /** Undo of [merge], the photos as they are now ([AlbumIdJournal]: a HEIC conversion may have moved one meanwhile). */
    fun unmerge(merged: MergedAlbums) {
        ids.since(merged.idMark) { batches -> store.update { it.unmerge(AlbumRemap.apply(merged.change, batches)) } } ?: return tooLate()
        prefs.update { it.unforget(merged.change.source.key, merged.prefsBefore) }
    }

    /** An Undo whose photos may have changed since in a way no longer known: putting back the old ids could point at a JPG in Trash. */
    private fun tooLate() {
        Log.i(TAG, "undo: refused, a photo id change it needed is forgotten")
        notify(AlbumText.UNDO_TOO_LATE)
    }

    /**
     * The confirmed merge of [source] into [target] (b46). Albums of the user's own merge in their store, with Undo. A
     * folder's files move through [transfer] as "Move to folder" moves them (its system dialog, progress, Cancel and
     * words; a move has no Undo), taken from [folders] (the device folders now). An album gone since the picker changes
     * nothing and says so.
     */
    internal fun confirmMerge(source: Album, target: Album, folders: List<Album>) {
        val names = prefs.flow.value
        val from = names.nameOf(source)
        val into = names.nameOf(target)
        if (source.virtual) {
            val merged = merge(source.key, target.key)
            if (merged == null) {
                Log.i(TAG, "merge: refused, an album of the user's own is gone")
                val gone = MergeTargets.gone(source, target) { store.flow.value.byKey(it) != null } ?: source
                notify(AlbumText.mergeGone(names.nameOf(gone)))
            } else {
                Log.i(TAG, "merge: ${merged.change.source.members.size} members, ${merged.change.added.size} new to the target")
                notify(AlbumText.merged(from, into), UNDO) { unmerge(merged) }
            }
            return
        }
        val move = MergeTargets.folderMove(source, target, folders)
        val gone = move.gone
        if (gone != null) {
            Log.i(TAG, "merge: refused, a folder is gone")
            notify(AlbumText.mergeGone(names.nameOf(gone)))
            return
        }
        scope.launch {
            // A backup run would take some files under their old folder and then again under the new one. The lock is held
            // for the whole move, the system dialog and the return from it included, so a run that starts meanwhile (the
            // automatic one when the app comes back to the front, or Back up now) ends at once (review 2, P2 3). It lives
            // in memory, so it never outlives the process.
            // Off the main thread: the first question of the flag loads the engine's library. Kept in a variable, so a cancel on the way back still leaves it.
            var inside = false
            try {
                withContext(Dispatchers.IO) { inside = running.tryEnter() }
                if (!inside) return@launch refusedForBackup()
                if (withContext(Dispatchers.IO) { backupWork() }) return@launch refusedForBackup()
                Log.i(TAG, "merge: ${move.items.size} files to move")
                // One system request for every file, as Move to folder asks; groups of 500 only when Android cannot take
                // one (owner decision 29 Dec 2026: no merge-only splitting, which would mean a dialog per 500 files).
                moveFiles(move.items, move.path, into, move = true, declined = AlbumText.NOTHING_MOVED)
            } finally {
                if (inside) running.exit()
            }
        }
    }

    private fun refusedForBackup() {
        Log.i(TAG, "merge: refused, a backup is running")
        notify(AlbumText.MERGE_BACKUP_RUNNING)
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

    /** Moves or copies [items] into [path] (shown as [name]) through [MediaActions], off the main thread ([moveFiles]). */
    internal fun transfer(items: List<MediaItem>, path: String, name: String, move: Boolean) {
        scope.launch { moveFiles(items, path, name, move) }
    }

    /**
     * [transfer]'s work, returning once it ended: a line with Cancel once it takes a while (design 5.6: over 50 items at
     * once), then how it went; [declined] is said when the system dialog was declined (Move to folder says nothing then:
     * the user knows).
     */
    private suspend fun moveFiles(items: List<MediaItem>, path: String, name: String, move: Boolean, declined: String? = null): Unit = coroutineScope {
        val stop = AtomicBoolean(false)
        val done = mutableIntStateOf(0)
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
        val outcome = files().transferAll(items, path, move, stop::get) { done.intValue = it }
        live.cancel()
        (AlbumText.transfer(outcome, move, name) ?: declined)?.let { notify(it) }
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
        private const val TAG = "AlbumHub"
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
        val app = context.applicationContext
        AlbumHub(
            OrganizeStores.virtualAlbums(context), OrganizeStores.albumPrefs(context), scope, { latest.value }, messages,
            backupWork = { FreeUpScheduler.backupWorkRunning(app) },
        )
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

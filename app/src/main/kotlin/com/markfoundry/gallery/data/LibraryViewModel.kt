package com.markfoundry.gallery.data

import android.app.Application
import android.content.pm.ApplicationInfo
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.sealedbucket.backup.cloud.engine.lostFiles
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The list the viewer is paging through and where it starts. [restored]: the viewer came back after the system killed the
 * app's process (core-29), so no page of it counts as one the user just opened (docs/PRIVATE-BLUR.md). [opening] numbers the
 * viewer it was opened for, so each viewer route knows its own session (ViewerOwner).
 */
data class ViewerSession(val items: List<MediaItem>, val index: Int, val restored: Boolean = false, val opening: Long = 0) {
    /**
     * The same viewer over another list (a photo trashed or gone, Undo, a converted copy): a restored viewer stays a restored one,
     * whatever replaces its list, so a page of a blurred folder it came back on can never turn into one shown sharp. It stays
     * that viewer's too (the same [opening]).
     */
    fun replaced(items: List<MediaItem>, index: Int): ViewerSession = copy(items = items, index = index.coerceIn(0, items.lastIndex.coerceAtLeast(0)))

    /** What is left once the viewer route of [opening] is popped: nothing when this is its session; a newer viewer's stays. */
    fun afterPop(opening: Long): ViewerSession? = takeUnless { it.opening == opening }
}

/** The app's one viewer session ([LibraryViewModel.viewer]) and the numbers of its openings; the main thread only. */
internal class ViewerSessions {
    private val _session = MutableStateFlow<ViewerSession?>(null)
    val session: StateFlow<ViewerSession?> = _session.asStateFlow()

    /** True once this process has opened a viewer: a viewer route with no session after that is a closed one, not a restored one. */
    @Volatile
    var opened = false
        private set

    /** The number of the last opening (ViewerSession.opening), and whether it was a restored one. */
    private var openings = 0L
    private var lastRestored = false

    /**
     * The opening no viewer route holds yet: [open] sets it, the restored open as well, and the first route drawn with that
     * session takes it ([take]). A viewer route drawn first after that finds nothing waiting for it (ViewerOwner).
     */
    var pending: Long? = null
        private set

    fun open(items: List<MediaItem>, index: Int, restored: Boolean = false) {
        if (items.isEmpty()) return
        opened = true
        val opening = ++openings
        pending = opening
        lastRestored = restored
        _session.value = ViewerSession(items, index.coerceIn(0, items.lastIndex), restored, opening = opening)
    }

    /** True for the route that takes [opening] while it waits; no route can take it after that. */
    fun take(opening: Long): Boolean = (opening == pending).also { if (it) pending = null }

    /**
     * Another list for the viewer that is open (Undo, a converted copy): it keeps what the open one is, a restored one included.
     * With no session left it goes to the viewer opened last, the one that asks, restored or not as that one was.
     */
    fun replace(items: List<MediaItem>, index: Int) {
        if (items.isEmpty()) return
        opened = true
        _session.value = _session.value?.replaced(items, index) ?: ViewerSession(items, index.coerceIn(0, items.lastIndex), lastRestored, openings)
    }

    /** A load found items of the session gone (deleted elsewhere): the same viewer over what is left, or none. */
    fun keepOnly(present: (MediaItem) -> Boolean) {
        val s = _session.value ?: return
        val kept = s.items.filter(present)
        if (kept.size != s.items.size) _session.value = if (kept.isEmpty()) null else s.replaced(kept, s.index)
    }

    fun close() {
        _session.value = null
    }

    /** The viewer route of [opening] was popped (ViewerOwner): its session ends, a newer viewer's stays. */
    fun end(opening: Long) {
        _session.update { it?.afterPop(opening) }
    }
}

/**
 * [LibraryViewModel.confirmedItems] with the external volumes MediaStore had mounted when the sync that made it read
 * the store (null when it would not say): one value, so whatever compares the two (People, review 1225b P1 1) never
 * sees a list from one read with the volumes of another.
 */
data class ConfirmedLibrary(val items: List<MediaItem>, val volumes: Set<String>?)

/** Rows read so far of [total] (0 until MediaStore said how many). */
data class IndexProgress(val read: Int, val total: Int)

/** The library index for the screens (design 5.4, 5.44, 5.46). */
data class IndexStatus(
    /** The first build of the index, or a rebuild, is reading MediaStore: its progress. */
    val reading: IndexProgress? = null,
    /** A rebuild asked for in Settings ("Rebuild library index") is waiting or running. */
    val rebuilding: Boolean = false,
    /** The last read of MediaStore failed (with nothing on screen, Photos shows its error state with "Rebuild"). */
    val failed: Boolean = false,
)

/**
 * The one place the screens read the library from. Everything is a StateFlow so every tab updates
 * when a photo is added, favourited or trashed, here or in another app.
 *
 * The library comes from the library index ([LibraryIndex], docs/PERFORMANCE.md): at start the saved index is on screen
 * at once, then a sync with MediaStore reads only what changed. [items] may therefore be the saved copy or, on a
 * first build, its first rows. Anything that deletes or forgets data because a photo is missing must read
 * [confirmedItems] instead.
 */
class LibraryViewModel(private val app: Application) : AndroidViewModel(app) {
    private val index = AppLibraryIndex.get(app)
    private val _access = MutableStateFlow(MediaAccess.current(app))
    val access: StateFlow<Access> = _access.asStateFlow()

    // The saved index, when the activity's preload already read it: the first composition draws it.
    private val preloaded = index.cachedNow?.takeIf { _access.value == Access.FULL }

    /** Newest first. null while the first load is running (or without access). */
    private val _items = MutableStateFlow(preloaded?.items)
    val items: StateFlow<List<MediaItem>?> = _items.asStateFlow()

    /**
     * The Photos grid's list (docs/CLOUD_GRID.md): [items] and, with them, the photos this phone moved to the cloud. [items] itself stays the
     * phone's files only; backup, Free up space, Cleanup and the scans read that.
     */
    private val grid by lazy {
        val freeUp = com.markfoundry.gallery.freeup.FreeUp.service(app)
        // The removed set is a file: it is opened off the main thread, at the first read of the records, not when Photos is first drawn.
        val hidden = kotlinx.coroutines.flow.flow { emitAll(com.markfoundry.gallery.cloudgrid.CloudHiddenStore.of(app).flow.map { it.ids }) }.flowOn(Dispatchers.IO)
        val copies = com.markfoundry.gallery.cloudgrid.MovedCopies({ target -> com.markfoundry.gallery.backup.BackupStores.ledger(app).records(target) })
        com.markfoundry.gallery.cloudgrid.GridTimelineSource(
            viewModelScope, items, freeUp.store.version, com.markfoundry.gallery.backup.BackupStores.config(app).flow, hidden,
            records = {
                // The destination and the ledger are asked only when a record could be a tile: a phone that never moved a photo reads one small folder.
                val all = freeUp.store.all().filter(com.markfoundry.gallery.cloudgrid.MovedRecords::isMoved)
                val place = if (all.isEmpty()) null else freeUp.destination().first
                com.markfoundry.gallery.cloudgrid.MovedRecords.read(all, place, System.currentTimeMillis() / 1000) { at, moved ->
                    copies.of(at.target, moved, com.markfoundry.gallery.cloudgrid.RestoreLedger.epoch.get())
                }
            },
            warn = { Log.w(TAG, it) },
            trash = _trashed,
            marks = backupMarks,
            onFirstTiles = { Log.i(TAG, "grid: first moved tiles, $it, ${android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()} ms after the process started") },
        )
    }

    /**
     * Photos came on with moved photos in it: what Android did meanwhile is settled first (a photo put back, or deleted after its days in
     * Trash: Free up space's own look, which sends no request and shows no dialog), at most once a minute unless [now], then the records are
     * read again.
     */
    fun lookAtMoved(now: Boolean = false, settle: Boolean = true) {
        val t = android.os.SystemClock.elapsedRealtime()
        if (!settle || (!now && movedLookedAt != 0L && t - movedLookedAt < MOVED_LOOK_EVERY_MS)) return grid.look()
        movedLookedAt = t
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val freeUp = com.markfoundry.gallery.freeup.FreeUp.service(app)
                if (freeUp.store.all().any { it.ofBucket && it.state == com.markfoundry.gallery.freeup.FreeUpState.IN_TRASH }) freeUp.recover(null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "lookAtMoved: the moved photos could not be settled, ${e.javaClass.simpleName}")
            }
            grid.look()
        }
    }

    private var movedLookedAt = 0L

    /**
     * Photos is on and shows moved photos: the previews that are not kept on this phone yet are asked for
     * ([com.markfoundry.gallery.cloudgrid.PreviewKeeper]: on Wi-Fi only, one pass at a time, never on a timer).
     */
    fun keepPreviews() {
        viewModelScope.launch(Dispatchers.IO) { com.markfoundry.gallery.cloudgrid.PreviewKeeper.phone(app).kick() }
    }

    /**
     * Which files are backed up to the cloud as they are now (docs/CLOUD_GRID.md, "Backup marks"): made off the main thread from the
     * backup's ledger, only while a screen collects it and only with a cloud destination set up.
     */
    val backupMarks: StateFlow<com.markfoundry.gallery.cloudgrid.BackupMarks> by lazy {
        com.markfoundry.gallery.cloudgrid.BackupMarksSource(
            viewModelScope, items,
            place = com.markfoundry.gallery.backup.BackupStores.config(app).flow.map { com.markfoundry.gallery.cloudgrid.MarksPlace(it.cloudTarget, it.folderOnThisPhone) },
            ledgerChanged = com.markfoundry.gallery.backup.SqliteBackupLedger.changes,
            rows = { target -> com.markfoundry.gallery.backup.BackupStores.ledger(app).records(target) },
            // The list the Back up page counts by (BackupStatus.read): a copy the bucket's last check found missing is no backup.
            // Not known is a failed read: the marks then say nothing, and take no copy for there.
            lost = { checkNotNull(com.markfoundry.gallery.backup.cloud.CloudSession.phoneRepository(app).lostFiles()) { "the lost list is not known" } },
            lostChanged = com.markfoundry.sealedbucket.backup.cloud.engine.LostListChanges.flow,
            warn = { Log.w(TAG, it) },
        ).marks
    }

    /** [com.markfoundry.gallery.cloudgrid.GridTimeline]: what Photos draws. */
    val timeline: StateFlow<com.markfoundry.gallery.cloudgrid.GridTimeline> get() = grid.timeline

    /** The Photos filter: all, on this phone, cloud only. */
    val gridFilter: MutableStateFlow<com.markfoundry.gallery.cloudgrid.GridFilter> get() = grid.filter

    private val _confirmed = MutableStateFlow<List<MediaItem>?>(null)

    /**
     * [items] once compared with MediaStore in this process: null until then (the saved copy shown at start and a
     * first build's first rows never appear here). People, Cleanup, the place index and anything else that forgets
     * what is not in the library reads this.
     */
    val confirmedItems: StateFlow<List<MediaItem>?> = _confirmed.asStateFlow()

    private val _confirmedLibrary = MutableStateFlow<ConfirmedLibrary?>(null)

    /** [confirmedItems] with the volumes of the sync that confirmed it ([ConfirmedLibrary]). */
    val confirmedLibrary: StateFlow<ConfirmedLibrary?> = _confirmedLibrary.asStateFlow()

    /** The volume names of the latest load's sync, confirmed with its list. */
    @Volatile
    private var syncedVolumes: Set<String>? = null

    private val _trashed = MutableStateFlow<List<MediaItem>>(emptyList())

    /** The Trash: always a plain read of MediaStore (never the saved index), published before [confirmedItems]. */
    val trashed: StateFlow<List<MediaItem>> = _trashed.asStateFlow()

    // Grouped off the main thread: a new load costs the frames nothing here.
    val albums: StateFlow<List<Album>> = _items
        .map { traced("Albums.from") { Albums.from(it.orEmpty()) } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _byId = MutableStateFlow<Map<Long, MediaItem>>(emptyMap())

    /** [items] by id, built with each load off the main thread (the viewer looks every page up in it). */
    val itemsById: StateFlow<Map<Long, MediaItem>> = _byId.asStateFlow()

    private val _canManage = MutableStateFlow(MediaManage.isGranted(app))
    val canManageMedia: StateFlow<Boolean> = _canManage.asStateFlow()

    private val sessions = ViewerSessions()
    val viewer: StateFlow<ViewerSession?> = sessions.session

    private val _syncing = MutableStateFlow(false)

    /** True while a load runs (the first and every refresh); screens show a progress line only when it is slow. */
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private val _status = MutableStateFlow(IndexStatus())

    /** A full read's progress ("Reading 4,120 of 15,312"), a rebuild running, or a read that failed. */
    val indexStatus: StateFlow<IndexStatus> = _status.asStateFlow()

    private val gate = RefreshGate()
    private val trashGate = TrashGate()
    private val rebuildAsked = AtomicBoolean(false)
    private val publishLock = Any()
    private var publishedVersion = preloaded?.version ?: -1L
    private var byIdOf: List<MediaItem>? = null
    private var exifJob: Job? = null
    private val exifThread = Executors.newSingleThreadExecutor { r ->
        // One low-priority thread: reading EXIF never competes with the grid's thumbnail loads.
        Thread(r, "library-exif").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()
    private val handler = Handler(Looper.getMainLooper())
    private val reloadSoon = Runnable { refresh() }
    private val observer = object : ContentObserver(handler) {
        // Other apps (camera, downloads) change the library while we are open: reload after the burst settles. With no
        // screen of the app showing nothing loads: coming back does (refreshIfChanged, on resume).
        override fun onChange(selfChange: Boolean) {
            if (!gate.heard(Perf.appVisible)) return
            handler.removeCallbacks(reloadSoon)
            handler.postDelayed(reloadSoon, 600)
        }
    }

    init {
        app.contentResolver.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
        refresh()
        if ((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) verifyOnATimer()
        followDates()
    }

    /**
     * Dates the user set in Photos (design 5.10, kept by the app only): each change resolves the library again, so
     * every screen regroups at once, without reading MediaStore.
     */
    private fun followDates() {
        viewModelScope.launch(Dispatchers.IO) {
            DateOverrideStore.get(app).flow.collect { index.refreshDates()?.let(::publish) }
        }
    }

    /**
     * Call after any change this app made, and whenever the library may have changed: it always loads. A load that is
     * running is not restarted; it runs once more when it ends (docs/PERFORMANCE.md).
     */
    fun refresh() {
        if (!gate.request()) return
        viewModelScope.launch {
            _syncing.value = true
            try {
                do {
                    val stamp = load()
                } while (gate.finished(stamp))
            } catch (e: Throwable) {
                gate.failed()
                throw e
            } finally {
                _syncing.value = false
            }
        }
    }

    /**
     * Call on resume: loads only when something may have changed since the last load (or the one running now) read
     * the store: a new generation, another access level, or partial access, which is always read again.
     */
    fun refreshIfChanged() {
        viewModelScope.launch {
            val access = MediaAccess.current(app)
            _access.value = access
            _canManage.value = MediaManage.isGranted(app)
            val stamp = if (access == Access.NONE) null else withContext(Dispatchers.IO) { LibraryStamp.read(app, access) }
            if (!gate.covers(stamp)) {
                refresh()
            } else if (access != Access.NONE) {
                // Nothing changed in the store, but the zone or the day may have: file-name and offset-less EXIF dates
                // are worked out again (review 1225b, P2 14).
                withContext(Dispatchers.IO) { index.refreshDates()?.let(::publish) }
            }
        }
    }

    /**
     * Settings, "Rebuild library index": reads MediaStore again into a new index file. The grid keeps what it shows
     * until the read is done; photos are never touched.
     */
    fun rebuildIndex() {
        rebuildAsked.set(true)
        _status.value = IndexStatus(reading = IndexProgress(0, 0), rebuilding = true)
        refresh()
    }

    /** One sync of the library index; returns the stamp of the store it read (null when unknown, failed or without access). */
    private suspend fun load(): LibraryStamp? {
        val access = MediaAccess.current(app)
        _access.value = access
        _canManage.value = MediaManage.isGranted(app)
        if (access == Access.NONE) {
            // Without access the app keeps nothing about the library, on screen or on disk.
            synchronized(publishLock) {
                _items.value = null
                _confirmed.value = null
                _confirmedLibrary.value = null
                _trashed.value = emptyList()
                _byId.value = emptyMap()
                byIdOf = null
            }
            withContext(Dispatchers.IO) { index.forget() }
            _status.value = idleStatus(failed = false)
            return null
        }
        gate.started(access)
        trashGate.loading()
        val rebuild = rebuildAsked.getAndSet(false)
        val synced = withContext(Dispatchers.IO) {
            // The saved index first (a cold start): the grid draws it while MediaStore is read.
            if (!rebuild) index.cached(access)?.let(::publish)
            // Progress is for a first build and a rebuild; any other full read happens under a grid that stays.
            val counted = rebuild || index.snapshot() == null
            // The trash is read alongside the library, not after it: the provider answers both at once.
            val bin = async { MediaSource.read(app, trashed = true) }
            val listener = object : IndexListener {
                override fun onVolumes(volumes: List<VolumeStamp>?) = gate.read(volumes?.let { LibraryStamp.of(access, it) })

                override fun onWindow(snapshot: IndexSnapshot) = publish(snapshot)

                override fun onProgress(read: Int, total: Int) {
                    if (counted) _status.value = IndexStatus(IndexProgress(read, total), rebuilding = rebuild)
                }
            }
            val synced = traced("Index.sync") { index.sync(access, listener, rebuild) }
            val binRead = bin.await()
            // Published here, not on the main thread: setting a StateFlow compares the old and new lists.
            if (synced is SyncResult.Done) {
                val trash = (binRead as? MediaRead.Items)?.items
                if (trash != null) _trashed.value = trash
                // Without the trash read, the live list shows but is not confirmed (nor is any later publish until a
                // load reads the Trash): People would take trashed photos for gone.
                syncedVolumes = synced.volumes?.mapTo(HashSet()) { it.name }
                trashGate.trashRead(trash != null)
                // The newest state: the EXIF step may have published past this sync's meanwhile.
                publish(index.snapshot() ?: synced.snapshot)
                if (trash == null) return@withContext null
            }
            synced
        }
        if (synced !is SyncResult.Done) {
            // A failed read (the media provider restarting) keeps the lists on screen instead of blanking the grid,
            // and the next resume reads again.
            _status.value = idleStatus(failed = synced != null)
            return null
        }
        _status.value = idleStatus(failed = false)
        // The viewer may be showing something that just disappeared (deleted elsewhere).
        val ids = _byId.value
        sessions.keepOnly { it.id in ids || it.expiresSec > 0 }
        startExifDates()
        return synced.volumes?.let { LibraryStamp.of(access, it) }
    }

    /** Between reads: a rebuild asked for while one ran is still waiting (it runs next), so it stays "rebuilding". */
    private fun idleStatus(failed: Boolean) =
        if (rebuildAsked.get()) IndexStatus(IndexProgress(0, 0), rebuilding = true, failed = failed) else IndexStatus(failed = failed)

    /**
     * Shows [snap] unless something newer is on screen already. Called from the load's IO thread and the EXIF thread;
     * setting a StateFlow compares the old and new values (a whole-library equals), so not on the main thread.
     */
    private fun publish(snap: IndexSnapshot) {
        synchronized(publishLock) {
            if (snap.version < publishedVersion) return
            publishedVersion = snap.version
            val list = snap.items
            if (byIdOf !== list) {
                traced("Library.publish") {
                    _byId.value = list.associateBy { it.id }
                    _items.value = list
                }
                byIdOf = list
            }
            if (trashGate.allows(snap)) {
                _confirmed.value = list
                _confirmedLibrary.value = ConfirmedLibrary(list, syncedVolumes)
            }
        }
    }

    /**
     * The EXIF date step (design 5.4, PLAN 4): photos whose date is only the file's time get their DateTimeOriginal
     * read, [EXIF_BATCH] at a time on a low-priority thread, at most [EXIF_PER_PASS] before a pause. The grid regroups
     * at most every [EXIF_PUBLISH_MS] while it runs. Results are saved, so a later start goes on where this one stopped.
     */
    private fun startExifDates() {
        if (exifJob?.isActive == true) return
        // A file that makes the reader throw must not take the app down (review 1225b, P2 8): the loop ends, and the next
        // load starts it again past what was saved.
        val failed = CoroutineExceptionHandler { _, e -> Log.e(TAG, "startExifDates: the EXIF step stopped", e) }
        exifJob = viewModelScope.launch(exifThread + failed) {
            var waiting: IndexSnapshot? = null
            var lastPublish = 0L
            var inPass = 0
            var found = 0
            var passStart = SystemClock.elapsedRealtime()
            fun logPass() = Log.i(
                TAG,
                "startExifDates: read $inPass photos in ${SystemClock.elapsedRealtime() - passStart} ms, $found dates found, ${index.exifPending()} left",
            )
            while (isActive) {
                val jobs = index.exifJobs(EXIF_BATCH)
                if (jobs.isEmpty()) break
                val results = traced("Index.exif") { jobs.map { ExifDateReader.read(app, it) } }
                found += results.count { it.date?.state == ExifState.FOUND }
                index.applyExif(results)?.let { waiting = it }
                inPass += jobs.size
                val passDone = inPass >= EXIF_PER_PASS
                val now = SystemClock.elapsedRealtime()
                val next = waiting
                if (next != null && (passDone || now - lastPublish >= EXIF_PUBLISH_MS)) {
                    publish(next)
                    waiting = null
                    lastPublish = now
                }
                if (passDone) {
                    logPass()
                    inPass = 0
                    found = 0
                    delay(EXIF_PAUSE_MS)
                    passStart = SystemClock.elapsedRealtime()
                }
            }
            waiting?.let(::publish)
            if (inPass > 0) logPass()
        }
    }

    /**
     * Debug builds only: every [VERIFY_EVERY_MS] the index is compared with a full read of MediaStore (count, ids and
     * content). A difference is logged as an error and healed at once (the index takes the full read).
     */
    private fun verifyOnATimer() {
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(VERIFY_EVERY_MS)
                val access = MediaAccess.current(app)
                if (_syncing.value || access == Access.NONE) continue
                val v = index.verify(access) ?: continue
                if (v.ok) {
                    Log.d(TAG, "verifyOnATimer: index matches MediaStore, ${v.index.count} rows")
                } else {
                    Log.e(TAG, "verifyOnATimer: index differed from MediaStore (missing=${v.missing} phantom=${v.phantom} differing=${v.differing}); healed")
                }
                index.snapshot()?.let(::publish)
            }
        }
    }

    /** [ViewerSessions.opened]. */
    val viewerOpened: Boolean get() = sessions.opened

    fun openViewer(items: List<MediaItem>, index: Int, restored: Boolean = false) = sessions.open(items, index, restored)

    /** [ViewerSessions.replace]. */
    fun replaceViewer(items: List<MediaItem>, index: Int) = sessions.replace(items, index)

    fun closeViewer() = sessions.close()

    /** [ViewerSessions.end]. */
    fun endViewer(opening: Long) = sessions.end(opening)

    /** [ViewerSessions.pending]. */
    internal val pendingOpening: Long? get() = sessions.pending

    /** [ViewerSessions.take]. */
    internal fun takeOpening(opening: Long) = sessions.take(opening)

    override fun onCleared() {
        app.contentResolver.unregisterContentObserver(observer)
        handler.removeCallbacks(reloadSoon)
        exifThread.close()
    }

    private companion object {
        const val TAG = "LibraryViewModel"
        const val EXIF_BATCH = 25
        const val EXIF_PER_PASS = 300
        const val EXIF_PUBLISH_MS = 2_000L
        const val EXIF_PAUSE_MS = 5_000L
        const val VERIFY_EVERY_MS = 60_000L
        const val MOVED_LOOK_EVERY_MS = 60_000L
    }
}

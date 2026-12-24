package com.markfoundry.gallery.data

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.Albums
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The list the viewer is paging through and where it starts. */
data class ViewerSession(val items: List<MediaItem>, val index: Int)

/**
 * The one place the screens read the library from. Everything is a StateFlow so every tab updates
 * when a photo is added, favourited or trashed, here or in another app.
 */
class LibraryViewModel(private val app: Application) : AndroidViewModel(app) {
    private val _access = MutableStateFlow(MediaAccess.current(app))
    val access: StateFlow<Access> = _access.asStateFlow()

    /** Newest first. null while the first load is running (or without access). */
    private val _items = MutableStateFlow<List<MediaItem>?>(null)
    val items: StateFlow<List<MediaItem>?> = _items.asStateFlow()

    private val _trashed = MutableStateFlow<List<MediaItem>>(emptyList())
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

    private val _viewer = MutableStateFlow<ViewerSession?>(null)
    val viewer: StateFlow<ViewerSession?> = _viewer.asStateFlow()

    private val _syncing = MutableStateFlow(false)

    /** True while a load runs (the first and every refresh); screens show a progress line only when it is slow. */
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private val gate = RefreshGate()
    private val handler = Handler(Looper.getMainLooper())
    private val reloadSoon = Runnable { refresh() }
    private val observer = object : ContentObserver(handler) {
        // Other apps (camera, downloads) change the library while we are open: reload after the burst settles.
        override fun onChange(selfChange: Boolean) {
            handler.removeCallbacks(reloadSoon)
            handler.postDelayed(reloadSoon, 600)
        }
    }

    init {
        app.contentResolver.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
        refresh()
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
            if (!gate.covers(stamp)) refresh()
        }
    }

    /** One read of the library; returns the stamp of the store it read (null when unknown or without access). */
    private suspend fun load(): LibraryStamp? {
        val access = MediaAccess.current(app)
        _access.value = access
        _canManage.value = MediaManage.isGranted(app)
        if (access == Access.NONE) {
            _items.value = null
            _trashed.value = emptyList()
            _byId.value = emptyMap()
            return null
        }
        val previous = _items.value
        gate.started(access)
        val stamp = withContext(Dispatchers.IO) {
            val read = LibraryStamp.read(app, access)
            gate.read(read)
            // The trash is read alongside the library, not after it: the provider answers both at once.
            val (liveRead, binRead) = coroutineScope {
                val bin = async { MediaSource.read(app, trashed = true) }
                traced("MediaSource.load") { MediaSource.read(app) } to bin.await()
            }
            // A failed read (the media provider restarting) keeps the lists on screen instead of blanking the grid,
            // and the next resume reads again.
            if (liveRead !is MediaRead.Items || binRead !is MediaRead.Items) {
                gate.failed()
                return@withContext null
            }
            val live = liveRead.items
            val bin = binRead.items
            // Compared and published here, not on the main thread: an unchanged library is not published again, and
            // setting a StateFlow compares the old and new values (a whole-library equals). Loads run one at a time.
            if (live != previous) {
                traced("Library.publish") {
                    _byId.value = live.associateBy { it.id }
                    _items.value = live
                }
            }
            _trashed.value = bin
            read
        }
        if (stamp == null) return null
        // The viewer may be showing something that just disappeared (deleted elsewhere).
        _viewer.value?.let { s ->
            val ids = _byId.value
            val kept = s.items.filter { it.id in ids || it.expiresSec > 0 }
            if (kept.size != s.items.size) _viewer.value = if (kept.isEmpty()) null else ViewerSession(kept, s.index.coerceIn(0, kept.lastIndex))
        }
        return stamp
    }

    fun openViewer(items: List<MediaItem>, index: Int) {
        if (items.isNotEmpty()) _viewer.value = ViewerSession(items, index.coerceIn(0, items.lastIndex))
    }

    fun closeViewer() {
        _viewer.value = null
    }

    override fun onCleared() {
        app.contentResolver.unregisterContentObserver(observer)
        handler.removeCallbacks(reloadSoon)
    }
}

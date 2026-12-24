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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    val albums: StateFlow<List<Album>> = _items
        .map { Albums.from(it.orEmpty()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _canManage = MutableStateFlow(MediaManage.isGranted(app))
    val canManageMedia: StateFlow<Boolean> = _canManage.asStateFlow()

    private val _viewer = MutableStateFlow<ViewerSession?>(null)
    val viewer: StateFlow<ViewerSession?> = _viewer.asStateFlow()

    private val _syncing = MutableStateFlow(false)

    /** True while a load runs (the first and every refresh); screens show a progress line only when it is slow. */
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private var loading: Job? = null
    private var generation = 0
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

    /** Call on resume and after any change this app made. Safe to call often: a running load is replaced. */
    fun refresh() {
        loading?.cancel()
        val run = ++generation
        loading = viewModelScope.launch {
            _syncing.value = true
            try {
                val access = MediaAccess.current(app)
                _access.value = access
                _canManage.value = MediaManage.isGranted(app)
                if (access == Access.NONE) {
                    _items.value = null
                    _trashed.value = emptyList()
                    return@launch
                }
                val (liveRead, binRead) = withContext(Dispatchers.IO) { MediaSource.read(app) to MediaSource.read(app, trashed = true) }
                // A failed read (the media provider restarting) keeps the lists on screen instead of blanking the grid.
                if (liveRead !is MediaRead.Items || binRead !is MediaRead.Items) return@launch
                val live = liveRead.items
                val bin = binRead.items
                _items.value = live
                _trashed.value = bin
                // The viewer may be showing something that just disappeared (deleted elsewhere).
                _viewer.value?.let { s ->
                    val ids = live.mapTo(HashSet()) { it.id }
                    val kept = s.items.filter { it.id in ids || it.expiresSec > 0 }
                    if (kept.size != s.items.size) _viewer.value = if (kept.isEmpty()) null else ViewerSession(kept, s.index.coerceIn(0, kept.lastIndex))
                }
            } finally {
                // A newer refresh owns the flag once it has started.
                if (run == generation) _syncing.value = false
            }
        }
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

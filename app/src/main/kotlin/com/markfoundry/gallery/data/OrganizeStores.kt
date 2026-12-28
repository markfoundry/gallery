package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.RecentlyDeleted
import com.markfoundry.gallery.domain.SearchHistory
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * A small value kept in one JSON file in app-private storage. Read once, then updated in memory at once and written
 * in the background, in order, through a fsynced temp file and a rename (so a crash never leaves half a file). A
 * file [isValid] rejects is kept as `<name>.bak` instead of being replaced; a file [isNewer] says a newer version of
 * the app wrote is read but never written over. [healthy] is false when either happened (or the file could not be read at all):
 * what the store holds now is not all the file held, and a reader that must not guess (Free up space) takes it as unknown.
 */
class JsonFileState<T> private constructor(
    private val file: File,
    private val encode: (T) -> String,
    private val writer: Executor,
    val readOnly: Boolean,
    initial: T,
    val movedAside: Boolean = false,
    /** A whole value written after a damaged file was put aside makes the store healthy again (the file now holds all the store does). */
    private val healsOnWrite: Boolean = false,
) {
    @Volatile private var putAside = movedAside

    /** The file was read whole and is written as usual: neither put aside as damaged (and not written whole since), nor unreadable, nor from a newer version. */
    val healthy: Boolean get() = !readOnly && !putAside

    constructor(
        file: File,
        decode: (String?) -> T,
        encode: (T) -> String,
        isValid: (String) -> Boolean = DurableJson::isJson,
        isNewer: (String) -> Boolean = { false },
        writer: Executor = SHARED_WRITER,
    ) : this(file, encode, writer, DurableJson.load(file, isValid, isNewer), decode)

    private constructor(file: File, encode: (T) -> String, writer: Executor, loaded: DurableJson.Loaded, decode: (String?) -> T) :
        this(file, encode, writer, loaded.readOnly, decode(loaded.text), loaded.movedAside != null)

    private val state = MutableStateFlow(initial)
    val flow: StateFlow<T> = state.asStateFlow()

    fun update(change: (T) -> T) {
        synchronized(this) { state.value = change(state.value) }
        if (readOnly) return
        // Each write saves the value as it is when the write runs, not when it was queued: two threads updating at
        // once may queue their writes in the other order, and the file must still end with the last value (review
        // 1225b, P2 3). Full or read-only storage: the in-memory value stays; the next change tries again.
        writer.execute { if (DurableJson.write(file, encode(state.value)) && healsOnWrite) putAside = false }
    }

    internal companion object {
        /** One writer for these files, so writes land in order. */
        val SHARED_WRITER: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "organize-store").apply { isDaemon = true } }

        /**
         * A store of one JSON object with an integer [versionKey], parsed once at start ([DurableJson.loadObject]): a
         * file of a [version] above this app's is read but never written over, a damaged one is kept as `.bak`.
         */
        fun <T> ofObject(
            file: File,
            decode: (JSONObject?) -> T,
            encode: (T) -> String,
            versionKey: String,
            version: Int,
            writer: Executor = SHARED_WRITER,
            healsOnWrite: Boolean = false,
        ): JsonFileState<T> {
            val loaded = DurableJson.loadObject(file, versionKey, version)
            return JsonFileState(file, encode, writer, loaded.readOnly, decode(loaded.obj), loaded.movedAside != null, healsOnWrite)
        }
    }
}

/** Pinned and hidden folders, folder sort, the user's own albums, and recent searches. One instance per process. */
object OrganizeStores {
    @Volatile private var albums: JsonFileState<AlbumPrefs>? = null
    @Volatile private var searches: JsonFileState<List<String>>? = null
    @Volatile private var virtual: JsonFileState<VirtualAlbums>? = null

    /** Ids this app deleted for good a moment ago: albums of the user's own drop them at the next reconcile. */
    val recentlyDeleted = RecentlyDeleted(System::currentTimeMillis)

    /** Albums the user made (photos from anywhere, nothing moved): `virtual_albums.json`. */
    fun virtualAlbums(context: Context): JsonFileState<VirtualAlbums> = virtual ?: synchronized(this) {
        virtual ?: virtualAlbumsAt(File(context.applicationContext.filesDir, "virtual_albums.json")).also { virtual = it }
    }

    /** A file from a newer version (a higher "version") is read but never written over; a damaged one is kept as .bak. */
    internal fun virtualAlbumsAt(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<VirtualAlbums> =
        JsonFileState.ofObject(file, VirtualAlbums::fromJsonObject, VirtualAlbums::toJson, "version", VirtualAlbums.VERSION, writer)

    fun albumPrefs(context: Context): JsonFileState<AlbumPrefs> = albums ?: synchronized(this) {
        albums ?: albumPrefsAt(File(context.applicationContext.filesDir, "album_prefs.json")).also { albums = it }
    }

    fun recentSearches(context: Context): JsonFileState<List<String>> = searches ?: synchronized(this) {
        searches ?: JsonFileState(
            File(context.applicationContext.filesDir, "recent_searches.json"), SearchHistory::fromJson, SearchHistory::toJson,
            isValid = DurableJson::isArray,
        ).also { searches = it }
    }

    /** Hidden and pinned folders: a file from a newer version (a higher "version") is never written over. */
    internal fun albumPrefsAt(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<AlbumPrefs> =
        JsonFileState.ofObject(file, AlbumPrefs::fromJsonObject, AlbumPrefs::toJson, "version", AlbumPrefs.VERSION, writer)
}

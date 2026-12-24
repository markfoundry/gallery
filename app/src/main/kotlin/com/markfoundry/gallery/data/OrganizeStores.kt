package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.SearchHistory
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A small value kept in one JSON file in app-private storage. Read once, then updated in memory at once and written
 * in the background, in order, through a fsynced temp file and a rename (so a crash never leaves half a file). A
 * file [isValid] rejects is kept as `<name>.bak` instead of being replaced; a file [isNewer] says a newer version of
 * the app wrote is read but never written over.
 */
class JsonFileState<T>(
    private val file: File,
    decode: (String?) -> T,
    private val encode: (T) -> String,
    isValid: (String) -> Boolean = DurableJson::isObject,
    isNewer: (String) -> Boolean = { false },
    private val writer: Executor = SHARED_WRITER,
) {
    private val loaded = DurableJson.load(file, isValid, isNewer)
    private val state = MutableStateFlow(decode(loaded.text))
    val flow: StateFlow<T> = state.asStateFlow()

    fun update(change: (T) -> T) {
        val next = synchronized(this) {
            val v = change(state.value)
            state.value = v
            v
        }
        if (loaded.readOnly) return
        // Full or read-only storage: the in-memory value stays; the next change tries again.
        writer.execute { DurableJson.write(file, encode(next)) }
    }

    internal companion object {
        /** One writer for these files, so writes land in order. */
        val SHARED_WRITER: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "organize-store").apply { isDaemon = true } }
    }
}

/** Pinned and hidden folders, folder sort, and recent searches. One instance per process. */
object OrganizeStores {
    @Volatile private var albums: JsonFileState<AlbumPrefs>? = null
    @Volatile private var searches: JsonFileState<List<String>>? = null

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
        JsonFileState(
            file, AlbumPrefs::fromJson, AlbumPrefs::toJson,
            isNewer = { DurableJson.newerThan(it, "version", AlbumPrefs.VERSION) },
            writer = writer,
        )
}

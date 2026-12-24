package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.SearchHistory
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A small value kept in one JSON file in app-private storage. Read once, then updated in memory at
 * once and written in the background (in order, through a temp file so a crash never leaves half a file).
 */
class JsonFileState<T>(
    private val file: File,
    decode: (String?) -> T,
    private val encode: (T) -> String,
) {
    private val state = MutableStateFlow(decode(file.takeIf { it.isFile }?.readText()))
    val flow: StateFlow<T> = state.asStateFlow()

    fun update(change: (T) -> T) {
        val next = synchronized(this) {
            val v = change(state.value)
            state.value = v
            v
        }
        writer.execute {
            try {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(encode(next))
                tmp.renameTo(file)
            } catch (_: Exception) {
                // Full or read-only storage: keep the in-memory value; the next change tries again.
            }
        }
    }

    private companion object {
        val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "organize-store").apply { isDaemon = true } }
    }
}

/** Pinned and hidden folders, folder sort, and recent searches. One instance per process. */
object OrganizeStores {
    @Volatile private var albums: JsonFileState<AlbumPrefs>? = null
    @Volatile private var searches: JsonFileState<List<String>>? = null

    fun albumPrefs(context: Context): JsonFileState<AlbumPrefs> = albums ?: synchronized(this) {
        albums ?: JsonFileState(File(context.applicationContext.filesDir, "album_prefs.json"), AlbumPrefs::fromJson, AlbumPrefs::toJson)
            .also { albums = it }
    }

    fun recentSearches(context: Context): JsonFileState<List<String>> = searches ?: synchronized(this) {
        searches ?: JsonFileState(File(context.applicationContext.filesDir, "recent_searches.json"), SearchHistory::fromJson, SearchHistory::toJson)
            .also { searches = it }
    }
}

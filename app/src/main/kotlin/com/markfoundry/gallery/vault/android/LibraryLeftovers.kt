package com.markfoundry.gallery.vault.android

import android.content.Context
import android.util.Log
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.PlaceIndex
import com.markfoundry.gallery.ml.PeopleRuntime
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * After Move to Vault: removes what the app itself still keeps in plain form about originals that are now in Trash,
 * through the owners' own hooks. The originals stay in Trash for 30 days (the done page says so); what goes now:
 * - share copies (`cache/share`, made by `MediaActions.share` without location) and Motion Photo clips
 *   (`cache/motion`, made by the viewer), both named `<MediaStore id>-...`;
 * - their faces in People (`PeopleEngine.forget`; nothing happens while People is off);
 * - their rows in the location index (`PlaceIndex.sync` with the library minus them; only when an index already
 *   holds rows, so this never starts one);
 * - dates set in Photos for them (`date_overrides.json`) and their places in albums of the user's own
 *   (`virtual_albums.json`): the Vault keeps the date itself, and the move takes them out of albums (review 1225b, P2 9).
 * Best effort and off the import's path: a failure here leaves what the next reconcile of each owner removes anyway.
 */
internal object LibraryLeftovers {
    private const val TAG = "VaultLeftovers"

    /** Cache folders whose files are named for a MediaStore id: "<id>-...". */
    private val CACHE_FOLDERS = listOf("share", "motion")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Deletes the files in [dirs] named for one of [ids] ("<id>-..."), and the folders so named with what is in them
     * (the cut-out's share copies are `share/<id>-<stamp>/<name>.png`). Returns how many went.
     */
    fun deleteCached(dirs: List<File>, ids: Set<Long>): Int {
        if (ids.isEmpty()) return 0
        var n = 0
        for (dir in dirs) {
            for (f in dir.listFiles().orEmpty()) {
                val id = f.name.substringBefore('-', "").toLongOrNull() ?: continue
                if (id in ids && f.deleteRecursively()) n++
            }
        }
        return n
    }

    /** [trashed]: source ids confirmed in Trash by the import. [library]: the library as the shell last read it. */
    fun purge(context: Context, trashed: Set<Long>, library: List<MediaItem>) {
        if (trashed.isEmpty()) return
        val app = context.applicationContext
        scope.launch {
            runCatching { deleteCached(CACHE_FOLDERS.map { File(app.cacheDir, it) }, trashed) }
                .onFailure { Log.w(TAG, "purge: cache copies not removed", it) }
            runCatching { PeopleRuntime.get(app).engine.let { it.forget(it.epoch, trashed) } }
                .onFailure { Log.w(TAG, "purge: faces not forgotten", it) }
            runCatching { forgetPlaces(app, trashed, library) }
                .onFailure { Log.w(TAG, "purge: places not forgotten", it) }
            runCatching { DateOverrideStore.get(app).forget(trashed) }
                .onFailure { Log.w(TAG, "purge: set dates not forgotten", it) }
            runCatching { OrganizeStores.virtualAlbums(app).update { it.without(trashed) } }
                .onFailure { Log.w(TAG, "purge: album places not forgotten", it) }
        }
    }

    private suspend fun forgetPlaces(app: Context, trashed: Set<Long>, library: List<MediaItem>) {
        // An empty library read would drop every row: only reconcile against a real list.
        if (library.isEmpty()) return
        val index = PlaceIndex.get(app)
        index.loaded.first { it }
        val keep = library.filter { it.id !in trashed }
        if (index.table.value.hasOthers(keep.mapTo(HashSet(keep.size)) { it.id })) index.sync(keep)
    }
}

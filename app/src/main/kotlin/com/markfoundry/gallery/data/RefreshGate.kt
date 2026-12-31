package com.markfoundry.gallery.data

import android.content.Context

/**
 * What the media store looked like when a load read it: the access level and, per volume, its version and
 * generation (the generation grows with every insert and update). Two equal stamps mean the same library, except
 * with partial access, where picking more photos changes what the app sees without touching the store.
 */
internal data class LibraryStamp(val access: Access, val volumes: List<String>) {
    val comparable: Boolean get() = access == Access.FULL

    companion object {
        /** Reads the stamp (a few provider calls: not on the main thread); null when the store will not say. */
        fun read(context: Context, access: Access): LibraryStamp? = MediaStoreProvider(context).volumes()?.let { of(access, it) }

        /** The stamp of [volumes] as the library index read them before a sync. */
        fun of(access: Access, volumes: List<VolumeStamp>): LibraryStamp =
            LibraryStamp(access, volumes.sortedBy { it.name }.map { "${it.name}:${it.version}:${it.generation}" })
    }
}

/**
 * When the library loads (docs/PERFORMANCE.md). A running load is never cancelled by a new request: its query would
 * go on in the media provider anyway, so two full reads would compete. The request makes it run once more when it
 * ends, which picks up whatever changed meanwhile. A check on resume ([covers]) needs no load at all when the store
 * still has the stamp of the last finished load or of the one running now.
 */
internal class RefreshGate {
    private var running = false
    private var again = false
    private var loadedStamp: LibraryStamp? = null
    private var runningAccess: Access? = null
    private var runningStamp: LibraryStamp? = null
    private var missed = false

    /** True: start a load now. False: one is running and will run once more when it ends. */
    @Synchronized
    fun request(): Boolean {
        if (running) {
            again = true
            return false
        }
        running = true
        missed = false
        return true
    }

    /**
     * The content observer heard a change. True: load once the burst settles ([visible]: a screen of the app shows). False:
     * the app is not on screen, where every photo the camera takes would read the whole library again for nobody; the
     * change is kept in mind instead, and the check on resume ([covers]) then loads whatever the store's stamp says.
     */
    @Synchronized
    fun heard(visible: Boolean): Boolean {
        if (!visible) missed = true
        return visible
    }

    /** The running load reads with [access]; its stamp follows in [read]. */
    @Synchronized
    fun started(access: Access) {
        runningAccess = access
        runningStamp = null
    }

    /** The running load read the store at [stamp] (null: the store would not say). */
    @Synchronized
    fun read(stamp: LibraryStamp?) {
        runningStamp = stamp
    }

    /** A load ended with [stamp]. True: load again (asked for while it ran); false: the gate is idle. */
    @Synchronized
    fun finished(stamp: LibraryStamp?): Boolean {
        loadedStamp = stamp
        runningAccess = null
        runningStamp = null
        if (again) {
            again = false
            missed = false
            return true
        }
        running = false
        return false
    }

    /** A load failed: forget what it read, so the next request loads. */
    @Synchronized
    fun failed() {
        loadedStamp = null
        runningAccess = null
        runningStamp = null
        again = false
        running = false
    }

    /**
     * True when the store at [stamp] needs no load: it is what the last load read, or a load with the same access is
     * reading it now (one that has not read its stamp yet started a moment ago, so it sees at least as much; changes
     * made meanwhile reach the content observer, which loads while the app is on screen). Never after a change that was
     * heard off screen and not loaded since ([heard]).
     */
    @Synchronized
    fun covers(stamp: LibraryStamp?): Boolean {
        if (missed || stamp == null || !stamp.comparable) return false
        if (stamp == loadedStamp) return true
        return running && runningAccess == stamp.access && (runningStamp == null || runningStamp == stamp)
    }
}

/**
 * Whether a library state may be confirmed, that is handed to what forgets photos missing from it (People, Cleanup,
 * album reconcile): only a whole, synced state ([IndexSnapshot.confirmed], [IndexSnapshot.complete]) while the Trash
 * read of the latest load succeeded (review 1225b, P2 2). Without that read a photo trashed elsewhere is in neither
 * list and would read as deleted, whichever publish (a load, the EXIF step, a date change) came next.
 */
internal class TrashGate {
    @Volatile
    private var trashRead = false

    /** A load starts: nothing is confirmed until its Trash read is in. */
    fun loading() {
        trashRead = false
    }

    /** The load's Trash read: [ok] when it answered (and the Trash list on screen is its answer). */
    fun trashRead(ok: Boolean) {
        trashRead = ok
    }

    fun allows(snap: IndexSnapshot): Boolean = trashRead && snap.confirmed && snap.complete
}

package com.markfoundry.gallery.convert

import android.content.Context
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.TagStore
import com.markfoundry.gallery.domain.FilePrint
import com.markfoundry.gallery.domain.TagIdChange
import com.markfoundry.gallery.ml.PeopleRuntime
import com.markfoundry.gallery.ml.PhotoMove
import com.markfoundry.gallery.ui.memories.MemoriesHub
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The app's own id-keyed stores, registered with [MediaIdRemap] once per process: dates set in Photos, albums of the
 * user's own, memory covers, People and tags (tags, ratings and colour labels). The JSON stores write in the background on one
 * thread; each answers only after [flush] says its write is on disk, so a remap is on disk before the JPG goes to Trash. A store
 * answers false (or throws) when it could not move or save the photo's data, and the converter then keeps the JPG.
 */
internal object BuiltInRemaps {
    private const val TAG = "MediaIdRemap"
    private const val FLUSH_SECONDS = 10L

    @Volatile private var registered = false

    fun register(context: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            val app = context.applicationContext
            MediaIdRemap.register(store("dates") { ch -> DateOverrideStore.get(app).remap { DateRemap.apply(it, ch) } })
            // Recorded with the write, so an album Undo held meanwhile (a merge's, a delete's) follows the photo too.
            MediaIdRemap.register(store("albums") { ch -> AlbumIdJournal.shared.recording(ch) { OrganizeStores.virtualAlbums(app).onChange { AlbumRemap.apply(it, ch) } } })
            MediaIdRemap.register(store("memory covers") { ch -> MemoriesHub.prefs(app).onChange { MemoryCoverRemap.apply(it, ch) } })
            MediaIdRemap.register(PeopleRemap(app, HeicLibrary(app)::versionOf))
            MediaIdRemap.register(TagsRemap(app))
            registered = true
        }
    }

    /** Waits until every queued JSON store write is on disk; false when some are still queued after [FLUSH_SECONDS]. */
    fun flush(): Boolean {
        val done = CountDownLatch(1)
        JsonFileState.SHARED_WRITER.execute { done.countDown() }
        val onDisk = done.await(FLUSH_SECONDS, TimeUnit.SECONDS)
        if (!onDisk) Log.w(TAG, "flush: store writes still queued after $FLUSH_SECONDS s")
        return onDisk
    }

    /** A JSON store: true only when its write is on disk, so a stuck writer keeps the JPG like any other store that could not save. */
    private fun store(name: String, block: (List<IdChange>) -> Unit) = object : MediaIdStore {
        override val name = name

        override fun remap(changes: List<IdChange>): Boolean {
            block(changes)
            return flush()
        }
    }

    /** Writes only when [change] changed something (the remaps hand back the same value otherwise). */
    private fun <T> JsonFileState<T>.onChange(change: (T) -> T) {
        if (change(flow.value) !== flow.value) update(change)
    }
}

/**
 * People: faces, names and cannot-links move with the photo, and its scan marker takes the new file's version so it
 * is not scanned again ([com.markfoundry.gallery.ml.PeopleEngine.movePhotos]). Nothing happens while People is off.
 */
private class PeopleRemap(private val app: Context, private val versionOf: (Long) -> Long) : MediaIdStore {
    override val name = "people"

    override fun remap(changes: List<IdChange>): Boolean {
        val engine = PeopleRuntime.get(app).engine
        engine.movePhotos(engine.epoch, changes.map { PhotoMove(it.oldId, it.newId, versionOf(it.newId)) })
        return true
    }
}

/** What the tags store is asked for a [IdChange]: the entry of the old file moves to the new one, by name, folder and size. */
internal fun tagChangesOf(changes: List<IdChange>): List<TagIdChange> = changes.map {
    TagIdChange(it.oldId, it.newId, FilePrint(it.old.name, it.old.path, it.old.size), FilePrint(it.new.name, it.new.path, it.new.size))
}

/**
 * Tags, star ratings and colour labels follow the photo ([TagStore.remap]). False when the tags could not be read or the move
 * could not be saved ([com.markfoundry.gallery.data.RemapResult.canTrashOriginal]): the converter then keeps the JPG, because
 * its tags would be left on a file in Trash and the HEIC would show none.
 */
private class TagsRemap(private val app: Context) : MediaIdStore {
    override val name = "tags"

    override fun remap(changes: List<IdChange>): Boolean = TagStore.get(app).remap(tagChangesOf(changes)).canTrashOriginal

    override fun ready(): Boolean = TagStore.get(app).healthy
}

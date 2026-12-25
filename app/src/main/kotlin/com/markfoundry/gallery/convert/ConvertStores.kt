package com.markfoundry.gallery.convert

import android.content.Context
import android.util.Log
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
 * user's own, memory covers and People. The JSON stores write in the background on one thread; [flush] waits for it,
 * so a remap is on disk before the JPG goes to Trash.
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
            MediaIdRemap.register(store("albums") { ch -> OrganizeStores.virtualAlbums(app).onChange { AlbumRemap.apply(it, ch) } })
            MediaIdRemap.register(store("memory covers") { ch -> MemoriesHub.prefs(app).onChange { MemoryCoverRemap.apply(it, ch) } })
            MediaIdRemap.register(PeopleRemap(app, HeicLibrary(app)::versionOf))
            // Tags, ratings and colour labels follow the new file (docs/TAGS.md, section 4).
            MediaIdRemap.register(store("tags") { ch -> TagStore.get(app).remap(ch.map { TagIdChange(it.oldId, it.newId, FilePrint(it.old.name, it.old.path, it.old.size), FilePrint(it.new.name, it.new.path, it.new.size)) }) })
            registered = true
        }
    }

    /** Waits until every queued JSON store write is on disk. */
    fun flush() {
        val done = CountDownLatch(1)
        JsonFileState.SHARED_WRITER.execute { done.countDown() }
        if (!done.await(FLUSH_SECONDS, TimeUnit.SECONDS)) Log.w(TAG, "flush: store writes still queued after $FLUSH_SECONDS s")
    }

    private fun store(name: String, block: (List<IdChange>) -> Unit) = object : MediaIdStore {
        override val name = name

        override fun remap(changes: List<IdChange>) = block(changes)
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

    override fun remap(changes: List<IdChange>) {
        val engine = PeopleRuntime.get(app).engine
        engine.movePhotos(engine.epoch, changes.map { PhotoMove(it.oldId, it.newId, versionOf(it.newId)) })
    }
}

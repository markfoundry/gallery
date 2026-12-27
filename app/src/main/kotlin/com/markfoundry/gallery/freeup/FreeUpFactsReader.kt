package com.markfoundry.gallery.freeup

import android.content.Context
import android.provider.MediaStore
import com.markfoundry.gallery.actions.OriginalBackups
import com.markfoundry.gallery.actions.RotateJournal
import com.markfoundry.gallery.convert.ConvertFiles
import com.markfoundry.gallery.convert.ConvertJournal
import com.markfoundry.gallery.convert.Step
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.data.TagStore
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.memories.MemoriesHub
import java.io.File

/**
 * Gathers [FreeUpFacts] on the phone (design 1.7): the app's own id-keyed stores (dates set in Photos, albums of the user's own,
 * memory covers, tags), the private folders, the writes that hold a photo (kept originals, turns, JPG to HEIC runs) and each item's
 * volume. A store that cannot be read is a doubt, and keeps every item. Face data is never read: it decides nothing here.
 * Blocking: off the main thread.
 */
object FreeUpFactsReader {
    private const val TAG = "FreeUpFacts"

    /** The single-photo converter's journal, beside the bulk one (`SingleEngine`'s own name: `FreeUpGuardsTest` reads it there). */
    internal const val SINGLE_JOURNAL = "single.jsonl"

    /** The folder of the turns' journals (`MediaActions`' own: `FreeUpGuardsTest` reads it there). */
    internal const val ROTATE_DIR = "rotate-journal"

    fun read(context: Context, items: List<MediaItem>, nowMs: Long): FreeUpFacts {
        val app = context.applicationContext
        var idUnknown = false
        val idData = HashSet<Long>()
        fun store(which: String, block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) {
                idUnknown = true
                Log.w(TAG, "read: the $which store could not be read, ${e.javaClass.simpleName}")
            }
        }
        store("dates") { DateOverrideStore.get(app).flow.value.entries.forEach { idData += it.id } }
        store("albums") { OrganizeStores.virtualAlbums(app).flow.value.albums.forEach { a -> a.members.forEach { idData += it.id } } }
        store("covers") { idData += MemoriesHub.prefs(app).flow.value.covers.values }
        store("tags") {
            val tags = TagStore.get(app)
            // While the saved tags cannot be read, no one can tell which photos have tags: all stay.
            if (!tags.healthy) {
                idUnknown = true
            } else {
                val library = tags.library
                for (item in items) if (library.entryOf(item)?.isEmpty == false) idData += item.id
            }
        }
        val privateFolders = try {
            PrivateFoldersStore.of(app).flow.value.keys
        } catch (e: Exception) {
            Log.w(TAG, "read: the private folders could not be read, ${e.javaClass.simpleName}")
            return FreeUpFacts(idDataUnknown = true, inUseUnknown = true)
        }
        var inUseUnknown = false
        val inUse = HashSet<Long>()
        try {
            inUse += OriginalBackups(File(app.noBackupFilesDir, OriginalBackups.DIR)).protectedIds(nowMs)
            val turns = RotateJournal(File(app.noBackupFilesDir, ROTATE_DIR))
            for (item in items) if (turns.pending(item.uri.toString()) != null) inUse += item.id
            for (file in listOf(ConvertFiles.journal(app), File(File(app.noBackupFilesDir, ConvertFiles.DIR), SINGLE_JOURNAL))) {
                if (!file.isFile) continue
                val run = ConvertJournal(file).load()
                if (run == null) {
                    inUseUnknown = true
                    continue
                }
                for (e in run.entries.values) {
                    val busy = e.step == Step.INSERTED || e.step == Step.PUBLISHED || e.step == Step.REMAPPED || (e.step == Step.TODO && !run.ended)
                    if (busy) {
                        inUse += e.sourceId
                        e.newId?.let { inUse += it }
                    }
                }
            }
        } catch (e: Exception) {
            inUseUnknown = true
            Log.w(TAG, "read: the writes in progress could not be read, ${e.javaClass.simpleName}")
        }
        return FreeUpFacts(
            idData = idData,
            idDataUnknown = idUnknown,
            privateFolders = privateFolders,
            inUse = inUse,
            inUseUnknown = inUseUnknown,
            volumes = volumes(app),
        )
    }

    /** Each library item's VOLUME_NAME, in one query; empty when MediaStore did not answer (then every item's volume is unknown, and it stays). */
    private fun volumes(context: Context): Map<Long, String> = try {
        context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME),
            null,
            null,
        )?.use { c ->
            val out = HashMap<Long, String>(c.count * 2)
            while (c.moveToNext()) if (!c.isNull(1)) out[c.getLong(0)] = c.getString(1)
            out
        } ?: emptyMap()
    } catch (e: Exception) {
        Log.w(TAG, "volumes: MediaStore did not answer, ${e.javaClass.simpleName}")
        emptyMap()
    }
}

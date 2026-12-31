package com.markfoundry.gallery.cloudgrid

import android.content.Context
import com.markfoundry.gallery.cloudlib.IntegHarness
import com.markfoundry.gallery.freeup.FreeUp
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpState
import com.markfoundry.gallery.log.Log
import kotlinx.coroutines.runBlocking

/**
 * Debug builds only, for the speed runs and the look of docs/CLOUD_GRID.md: makes the integration harness's bucket ([IntegHarness]: photos and a
 * video sealed on this phone with the real format, no network) and files each of its items as a photo this phone moved and Android deleted
 * from Trash: a real record in the free-up store, of the harness's destination. Photos then reads them as it reads any move's: the real
 * records, the real session (its key unwrapped, offline) and the real sealed thumbnails. With [previews] each preview is kept as a move's
 * check keeps it ([MovePreviews]); without, the tiles are the ones of a move that could not keep them.
 */
object CloudGridPerf {
    private const val TAG = "CloudGridPerf"

    /** Library ids no file has: a moved photo's row is gone. */
    private const val FIRST_ID = 9_000_000_000L

    /** [count] photos (and the harness's own few) moved, their dates spread evenly from [firstMs] to [lastMs]. */
    fun seed(context: Context, count: Int, firstMs: Long, lastMs: Long, previews: Boolean) {
        val app = context.applicationContext
        val entries = IntegHarness.seed(app, count).filter { it.folder == IntegHarness.FOLDER && it.sha256 != null }
        val freeUp = FreeUp.service(app)
        val place = freeUp.destination().first
        if (place == null || !place.isBucket) {
            Log.w(TAG, "seed: the harness destination is not the backup's, no record written")
            return
        }
        val step = (lastMs - firstMs) / entries.size.coerceAtLeast(1)
        val now = System.currentTimeMillis()
        val records = entries.mapIndexed { n, e ->
            FreeUpRecord(
                target = place.target, stamp = place.stamp, mediaId = FIRST_ID + n, key = e.folder + e.name, name = e.name, folder = e.folder, mime = e.mime,
                video = e.mime.startsWith("video/"), untyped = false, sizeBytes = e.size, modifiedMs = e.modifiedMs, generation = 0, sha256 = "",
                destPath = MovedRecords.OBJECTS + e.id, favorite = false, takenMs = firstMs + n * step, group = "", state = FreeUpState.FREED,
                trashedAt = now, freedAt = now, lookedAfter = true,
            )
        }
        freeUp.store.put(records)
        val kept = if (previews) runBlocking { MovePreviews.phone(app, { Log.w(TAG, it) }).keep(entries.map { it.id }) } else 0
        Log.i(TAG, "seed: ${records.size} moved records, $kept previews kept")
    }

    /** The records [seed] wrote, of any destination. */
    fun clean(context: Context) {
        val store = FreeUp.service(context.applicationContext).store
        val mine = store.all().filter { it.mediaId >= FIRST_ID }.map { it.storeKey }
        store.remove(mine)
        Log.i(TAG, "clean: ${mine.size} moved records removed")
    }
}

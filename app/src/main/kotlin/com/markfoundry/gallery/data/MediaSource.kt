package com.markfoundry.gallery.data

import android.content.Context
import android.database.Cursor
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as C

/** One read of the library: the items, or a failure that must never be taken for "no photos". */
sealed interface MediaRead {
    data class Items(val items: List<MediaItem>) : MediaRead

    /**
     * The provider gave no cursor ([cause] null: MediaProvider restarting, the volume not mounted) or failed while
     * answering. Anything that deletes or forgets data (People, Cleanup) must keep what it has.
     */
    class Failed(val reason: String, val cause: Throwable? = null) : MediaRead
}

/**
 * The cursor with its first window filled (`count`, so a trace section ends when the provider has answered), or closed
 * and the failure thrown on: a cursor whose count throws never leaks (review 1225b, P2 14).
 */
internal fun Cursor.filled(): Cursor = try {
    count
    this
} catch (e: Throwable) {
    close()
    throw e
}

/**
 * Reads every photo and video the app is allowed to see, newest first. Trashed items are excluded unless [trashed].
 * Dates the user set in Photos ([DateOverrideStore]) apply, as in the library index.
 */
object MediaSource {
    private val projection = arrayOf(
        C._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, C.MIME_TYPE, C.DISPLAY_NAME,
        C.DATE_TAKEN, C.DATE_ADDED, C.DATE_MODIFIED, C.SIZE, C.WIDTH, C.HEIGHT, C.DURATION,
        C.BUCKET_DISPLAY_NAME, C.RELATIVE_PATH, C.IS_FAVORITE, C.DATE_EXPIRES,
    )

    /** The library, or [MediaRead.Failed] when it could not be read. Use this wherever an empty answer would delete something. */
    fun read(context: Context, trashed: Boolean = false): MediaRead {
        fun args(selection: String) = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
        }
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val name = if (trashed) "MediaSource.trashed" else "MediaSource.live"
        // The query section ends when the first window of rows is filled; the rest of the read is the row loop.
        val dates = DateOverrideStore.get(context).flow.value
        val gate = if (trashed) MediaQuery.trashGate else MediaQuery.liveGate
        return readCursor(dates, HiddenFolders.primary()) {
            traced("$name.query") { MediaQuery.both(null, gate) { context.contentResolver.query(uri, projection, args(it), null) }?.filled() }
        }
    }

    /**
     * The library's items named exactly [name], in any folder and out of Trash, read and typed as [read] does: a restore works out the backup key
     * of a file it just published from them (the `key#id` rule only ever joins files of one name). [MediaRead.Failed] when it could not be read.
     */
    internal fun readNamed(context: Context, name: String): MediaRead {
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val dates = DateOverrideStore.get(context).flow.value
        return readCursor(dates, HiddenFolders.primary()) {
            MediaQuery.both("${C.DISPLAY_NAME} = ?") { selection ->
                val args = Bundle().apply {
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(name))
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
                }
                context.contentResolver.query(uri, projection, args, null)
            }?.filled()
        }
    }

    /**
     * As before [read] existed: an empty list when there was no cursor, and the provider's exception thrown. Kept for
     * screens that only display; [MediaRead.Failed] tells the two cases apart.
     */
    fun load(context: Context, trashed: Boolean = false): List<MediaItem> = when (val r = read(context, trashed)) {
        is MediaRead.Items -> r.items
        is MediaRead.Failed -> r.cause?.let { throw it } ?: emptyList()
    }

    /** The cursor side of [read]: rows, newest first; no cursor or an exception (opening or half way) is a failure. */
    internal fun readCursor(dates: DateOverrides = DateOverrides.EMPTY, hidden: HiddenFolders = HiddenFolders { false }, query: () -> Cursor?): MediaRead = try {
        val cursor = query() ?: return MediaRead.Failed("no cursor")
        cursor.use { MediaRead.Items(rows(it, dates, hidden)) }
    } catch (e: Exception) {
        MediaRead.Failed(e.javaClass.simpleName, e)
    }

    /**
     * The rows of [c] as items, newest first (tests read a fake cursor). Rows that are not photos or videos, and
     * untyped rows in [hidden] folders, are left out ([RowTyper]).
     */
    internal fun read(c: Cursor, dates: DateOverrides = DateOverrides.EMPTY, hidden: HiddenFolders = HiddenFolders { false }): List<MediaItem> =
        rows(c, dates, hidden)

    private fun rows(c: Cursor, dates: DateOverrides, hidden: HiddenFolders): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val typer = RowTyper(hidden)
        val iId = c.getColumnIndexOrThrow(C._ID)
        val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
        val iMime = c.getColumnIndexOrThrow(C.MIME_TYPE)
        val iName = c.getColumnIndexOrThrow(C.DISPLAY_NAME)
        val iTaken = c.getColumnIndexOrThrow(C.DATE_TAKEN)
        val iAdded = c.getColumnIndexOrThrow(C.DATE_ADDED)
        val iMod = c.getColumnIndexOrThrow(C.DATE_MODIFIED)
        val iSize = c.getColumnIndexOrThrow(C.SIZE)
        val iW = c.getColumnIndexOrThrow(C.WIDTH)
        val iH = c.getColumnIndexOrThrow(C.HEIGHT)
        val iDur = c.getColumnIndexOrThrow(C.DURATION)
        val iBucket = c.getColumnIndexOrThrow(C.BUCKET_DISPLAY_NAME)
        val iPath = c.getColumnIndexOrThrow(C.RELATIVE_PATH)
        val iFav = c.getColumnIndexOrThrow(C.IS_FAVORITE)
        val iExp = c.getColumnIndexOrThrow(C.DATE_EXPIRES)
        while (c.moveToNext()) {
            val id = c.getLong(iId)
            val name = c.getString(iName).orEmpty()
            val path = c.getString(iPath).orEmpty()
            typer.type(c.getInt(iType), c.getString(iMime), name, path)
            if (typer.hidden) continue
            val size = c.getLong(iSize)
            val set = if (dates.isEmpty) null else dates.find(id, path, name, size)
            val date = DateResolver.resolve(c.getLong(iTaken), name, c.getLong(iMod), c.getLong(iAdded), setMs = set?.ms, setEstimated = set?.estimated == true)
            out += MediaItem(
                id = id,
                isVideo = typer.isVideo,
                mime = typer.mime,
                name = name,
                takenMs = date.millis,
                dateSource = date.source,
                sizeBytes = size,
                width = c.getInt(iW),
                height = c.getInt(iH),
                durationMs = c.getLong(iDur),
                bucket = c.getString(iBucket).orEmpty(),
                relativePath = path,
                favorite = c.getInt(iFav) == 1,
                expiresSec = c.getLong(iExp),
                addedSec = c.getLong(iAdded),
                modifiedSec = c.getLong(iMod),
                untyped = typer.untyped,
            )
        }
        // Newest first; id breaks ties so the order is stable between reloads.
        out.sortWith(compareByDescending<MediaItem> { it.takenMs }.thenByDescending { it.id })
        return out
    }
}

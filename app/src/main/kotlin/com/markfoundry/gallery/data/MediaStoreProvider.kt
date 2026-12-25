package com.markfoundry.gallery.data

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as C
import com.markfoundry.gallery.log.Log

/**
 * MediaStore for the library index. Every read uses the same selection as [MediaSource] (photos and videos, the trash
 * left out, pending rows as MediaStore gives them by default), so a diff, a fetch by id and a full read always cover
 * the same rows. A missing cursor or an exception is a failed read (null), never an empty library.
 */
class MediaStoreProvider(context: Context) : MediaProvider {
    private val app = context.applicationContext
    private val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    override fun volumes(): List<VolumeStamp>? = try {
        MediaStore.getExternalVolumeNames(app).sorted().map { v -> VolumeStamp(v, MediaStore.getVersion(app, v), MediaStore.getGeneration(app, v)) }
    } catch (e: Exception) {
        Log.w(TAG, "volumes: MediaStore would not say", e)
        null
    }

    override fun readAll(window: Int, onWindow: (List<IndexRow>) -> Unit, onProgress: (read: Int, total: Int) -> Unit): List<IndexRow>? =
        // Newest files first, so a first build's first window holds what the top of the grid shows (typed rows come
        // first, then the few untyped ones, each half newest first).
        query(IndexRowReader.PROJECTION, "Index.readAll.query", sort = "${C.DATE_MODIFIED} DESC") { c ->
            val reader = IndexRowReader(c, HiddenFolders.primary())
            val total = c.count
            val out = ArrayList<IndexRow>(total)
            while (c.moveToNext()) {
                out += reader.read()
                if (out.size == window) onWindow(ArrayList(out))
                if (out.size % PROGRESS_EVERY == 0) onProgress(out.size, total)
            }
            onProgress(out.size, total)
            out
        }

    override fun generations(): IdGenerations? = query(arrayOf(C._ID, C.GENERATION_MODIFIED), "Index.ids.query") { c ->
        val n = c.count
        val ids = LongArray(n)
        val gens = LongArray(n)
        var i = 0
        while (c.moveToNext() && i < n) {
            ids[i] = c.getLong(0)
            gens[i] = c.getLong(1)
            i++
        }
        if (i == n) IdGenerations(ids, gens) else IdGenerations(ids.copyOf(i), gens.copyOf(i))
    }

    override fun rows(ids: LongArray): List<IndexRow>? {
        val out = ArrayList<IndexRow>(ids.size)
        for (chunk in ids.toList().chunked(FETCH_CHUNK)) {
            val selection = "${C._ID} IN (${chunk.joinToString(",") { "?" }})"
            val got = query(IndexRowReader.PROJECTION, "Index.fetch.query", selection, chunk.map(Long::toString)) { c ->
                val reader = IndexRowReader(c, HiddenFolders.primary())
                buildList<IndexRow> { while (c.moveToNext()) add(reader.read()) }
            } ?: return null
            out += got
        }
        return out
    }

    private fun <T> query(projection: Array<String>, section: String, extra: String? = null, extraArgs: List<String> = emptyList(), sort: String? = null, read: (Cursor) -> T): T? = try {
        traced(section) { MediaQuery.both(extra, MediaQuery.liveGate) { app.contentResolver.query(uri, projection, args(it, extraArgs, sort), null) }?.filled() }?.use(read)
    } catch (e: Exception) {
        Log.w(TAG, "query: $section failed", e)
        null
    }

    private fun args(selection: String, extraArgs: List<String>, sort: String?) = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
        if (extraArgs.isNotEmpty()) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, extraArgs.toTypedArray())
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
        if (sort != null) putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sort)
    }

    private companion object {
        const val TAG = "LibraryIndex"
        const val PROGRESS_EVERY = 250

        /** Ids per `IN (...)`: well under SQLite's bound-argument limit. */
        const val FETCH_CHUNK = 500
    }
}

/**
 * A MediaStore cursor's rows as [IndexRow]s; columns looked up once. Repeated strings (folders, types) are shared.
 * Every row is read (the id pass lists them all); [hidden] marks the untyped ones in hidden folders ([RowTyper]).
 */
internal class IndexRowReader(private val c: Cursor, hidden: HiddenFolders = HiddenFolders { false }) {
    private val typer = RowTyper(hidden)
    private val iId = c.getColumnIndexOrThrow(C._ID)
    private val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
    private val iMime = c.getColumnIndexOrThrow(C.MIME_TYPE)
    private val iName = c.getColumnIndexOrThrow(C.DISPLAY_NAME)
    private val iTaken = c.getColumnIndexOrThrow(C.DATE_TAKEN)
    private val iAdded = c.getColumnIndexOrThrow(C.DATE_ADDED)
    private val iMod = c.getColumnIndexOrThrow(C.DATE_MODIFIED)
    private val iSize = c.getColumnIndexOrThrow(C.SIZE)
    private val iW = c.getColumnIndexOrThrow(C.WIDTH)
    private val iH = c.getColumnIndexOrThrow(C.HEIGHT)
    private val iDur = c.getColumnIndexOrThrow(C.DURATION)
    private val iBucket = c.getColumnIndexOrThrow(C.BUCKET_DISPLAY_NAME)
    private val iPath = c.getColumnIndexOrThrow(C.RELATIVE_PATH)
    private val iFav = c.getColumnIndexOrThrow(C.IS_FAVORITE)
    private val iExp = c.getColumnIndexOrThrow(C.DATE_EXPIRES)
    private val iGen = c.getColumnIndexOrThrow(C.GENERATION_MODIFIED)
    private val strings = HashMap<String, String>()

    private fun shared(i: Int): String = c.getString(i)?.let { s -> strings.getOrPut(s) { s } }.orEmpty()

    /** The row the cursor is on. */
    fun read(): IndexRow {
        val name = c.getString(iName).orEmpty()
        val path = shared(iPath)
        typer.type(c.getInt(iType), c.getString(iMime), name, path)
        return IndexRow(
            id = c.getLong(iId),
            isVideo = typer.isVideo,
            mime = typer.mime,
            name = name,
            takenMs = c.getLong(iTaken),
            addedSec = c.getLong(iAdded),
            modifiedSec = c.getLong(iMod),
            sizeBytes = c.getLong(iSize),
            width = c.getInt(iW),
            height = c.getInt(iH),
            durationMs = c.getLong(iDur),
            bucket = shared(iBucket),
            relativePath = path,
            favorite = c.getInt(iFav) == 1,
            expiresSec = c.getLong(iExp),
            generation = c.getLong(iGen),
            untyped = typer.untyped,
            hidden = typer.hidden,
        )
    }

    companion object {
        val PROJECTION = arrayOf(
            C._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, C.MIME_TYPE, C.DISPLAY_NAME,
            C.DATE_TAKEN, C.DATE_ADDED, C.DATE_MODIFIED, C.SIZE, C.WIDTH, C.HEIGHT, C.DURATION,
            C.BUCKET_DISPLAY_NAME, C.RELATIVE_PATH, C.IS_FAVORITE, C.DATE_EXPIRES, C.GENERATION_MODIFIED,
        )
    }
}

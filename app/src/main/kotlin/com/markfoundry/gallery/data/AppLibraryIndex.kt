package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.log.Log

/** The process's one [LibraryIndex]: MediaStore and the SQLite file. [preload] starts reading the file early. */
object AppLibraryIndex {
    private const val TAG = "LibraryIndex"

    @Volatile
    private var instance: LibraryIndex? = null

    fun get(context: Context): LibraryIndex = instance ?: synchronized(this) {
        instance ?: create(context.applicationContext).also { instance = it }
    }

    /**
     * Reads the saved index on a background thread while the activity is created, so the grid's first frames can
     * draw it ([LibraryIndex.cachedNow]). Called from `MainActivity.onCreate`, not the Application: a background
     * start (a People scan) never needs it.
     */
    fun preload(context: Context) {
        val app = context.applicationContext
        Thread({ runCatching { get(app).cached(MediaAccess.current(app)) } }, "library-index-preload").apply { isDaemon = true }.start()
    }

    private fun create(app: Context) = LibraryIndex(
        SqliteIndexStore(app),
        MediaStoreProvider(app),
        log = { message, error -> if (error != null) Log.w(TAG, message, error) else Log.i(TAG, message) },
        overrides = { DateOverrideStore.get(app).flow.value },
    )

    /** Bytes the index takes on disk (Settings > Privacy). */
    fun sizeBytes(context: Context): Long = java.io.File(context.noBackupFilesDir, SqliteIndexStore.FILE_NAME).let { f ->
        listOf("", "-wal", "-shm").sumOf { java.io.File(f.path + it).length() }
    }
}

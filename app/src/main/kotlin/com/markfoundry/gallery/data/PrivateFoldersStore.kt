package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.domain.PrivateFolders
import java.io.File
import java.util.concurrent.Executor

/** Where the blurred folders are saved: `private_folders.json` in the app's own files (docs/PRIVATE-BLUR.md). */
object PrivateFoldersStore {
    const val FILE_NAME = "private_folders.json"

    private val shared = java.util.concurrent.ConcurrentHashMap<String, JsonFileState<PrivateFolders>>()

    /**
     * The one store of this process: every screen and reader (the blur, the cloud library, Free up space) sees a mark the moment it is made,
     * instead of the file as it was when it asked.
     */
    fun of(context: Context): JsonFileState<PrivateFolders> {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        return shared.computeIfAbsent(file.absolutePath) { at(file) }
    }

    /**
     * A file from a newer version (a higher "version") is read but never written over; a damaged one is kept as .bak, and the store is healthy again
     * once the user's marks are written whole (the one store of the process would otherwise say "not all the marks are known" until the app ends).
     */
    internal fun at(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<PrivateFolders> =
        JsonFileState.ofObject(file, PrivateFolders::fromJsonObject, PrivateFolders::toJson, "version", PrivateFolders.VERSION, writer, healsOnWrite = true)
}

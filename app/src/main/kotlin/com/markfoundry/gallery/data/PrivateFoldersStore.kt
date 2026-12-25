package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.domain.PrivateFolders
import java.io.File
import java.util.concurrent.Executor

/** Where the blurred folders are saved: `private_folders.json` in the app's own files (docs/PRIVATE-BLUR.md). */
object PrivateFoldersStore {
    const val FILE_NAME = "private_folders.json"

    fun of(context: Context): JsonFileState<PrivateFolders> = at(File(context.applicationContext.filesDir, FILE_NAME))

    /** A file from a newer version (a higher "version") is read but never written over; a damaged one is kept as .bak. */
    internal fun at(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<PrivateFolders> =
        JsonFileState.ofObject(file, PrivateFolders::fromJsonObject, PrivateFolders::toJson, "version", PrivateFolders.VERSION, writer)
}

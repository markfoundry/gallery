package com.markfoundry.gallery.ui.drives

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.data.JsonFileState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A JSON store of the drives or the backup, opened with its file read off the main thread: the first call of
 * `DriveStores.grants` or `BackupStores.config` reads the file, and a screen must not do that while it draws. Null until
 * the store is there (a few milliseconds).
 */
@Composable
fun <T> rememberOpenedStore(open: (Context) -> JsonFileState<T>): JsonFileState<T>? {
    val context = LocalContext.current
    val store by produceState<JsonFileState<T>?>(null, context) { value = withContext(Dispatchers.IO) { open(context) } }
    return store
}

/** The value of a store that may not be opened yet: [initial] until it is, then every change. */
@Composable
fun <T> JsonFileState<T>?.valueOr(initial: T): T {
    val store = this
    val current by produceState(initial, store) {
        if (store != null) store.flow.collect { value = it }
    }
    return current
}

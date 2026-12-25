package com.markfoundry.gallery.ui.tags

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.TagStore
import com.markfoundry.gallery.domain.TagLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/** The app's [TagStore]; null for the moment it takes to open the database (off the main thread). */
@Composable
fun rememberTagStore(): TagStore? {
    val context = LocalContext.current
    val store by produceState(TagStore.peek(), context) {
        if (value == null) value = withContext(Dispatchers.IO) { TagStore.get(context) }
    }
    return store
}

/** Every tag, rating and label, following changes; empty until the database is read. */
@Composable
fun rememberTagLibrary(): TagLibrary {
    val store = rememberTagStore()
    val flow = remember(store) { store?.flow ?: MutableStateFlow(TagLibrary.EMPTY) }
    val library by flow.collectAsStateWithLifecycle()
    return library
}

/**
 * Keeps the tags in step with the library (the shell calls this once, like the album hub): after each full read of the
 * library and Trash, photos that moved to a new id keep their tags, and photos gone for 30 days are forgotten
 * ([TagLibrary.reconcile]). Full access only: a partial view never forgets anything.
 */
@Composable
fun rememberTagReconcile(vm: LibraryViewModel) {
    val store = rememberTagStore() ?: return
    LaunchedEffect(store, vm) {
        combine(vm.confirmedItems, vm.trashed, vm.access) { live, bin, access -> Triple(live, bin, access) }.collectLatest { (live, bin, access) ->
            if (live == null || access != Access.FULL) return@collectLatest
            // Lets a reload settle: the library and Trash lists arrive one after the other.
            delay(RECONCILE_AFTER_MS)
            withContext(Dispatchers.Default) { store.reconcile(live, bin, OrganizeStores.recentlyDeleted.ids()) }
        }
    }
}

private const val RECONCILE_AFTER_MS = 800L

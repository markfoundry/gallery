package com.markfoundry.gallery.ui.tags

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.TagStore
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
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

/**
 * What the tag screens show when the saved tags could not be read (the store then changes and writes nothing, so they
 * cannot be lost): the plain facts and a button that reads the file again.
 */
@Composable
internal fun TagsUnreadable(store: TagStore, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = Spacing.s).semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(TagText.UNREADABLE_TITLE, style = MaterialTheme.typography.titleMedium)
        Text(TagText.UNREADABLE_BODY, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { scope.launch(Dispatchers.IO) { store.retryLoad() } }, modifier = Modifier.heightIn(min = Spacing.touchTarget)) {
            Text(dotCase(TagText.TRY_AGAIN))
        }
    }
}

/**
 * The notice shown once when a damaged tags file was set aside and a new one started (the old one is kept, not deleted):
 * nothing when there is nothing to say. "OK" dismisses it for good; it is saved, so a restart before it was seen still shows it.
 */
@Composable
internal fun TagsKeptCopyNotice(store: TagStore, modifier: Modifier = Modifier) {
    val library by store.flow.collectAsStateWithLifecycle()
    if (!library.keptCopy) return
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = Spacing.s).semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(TagText.KEPT_COPY_TITLE, style = MaterialTheme.typography.titleMedium)
        Text(TagText.KEPT_COPY_BODY, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { scope.launch { store.edit { it.setKeptCopy(false) } } }, modifier = Modifier.heightIn(min = Spacing.touchTarget)) {
            Text(dotCase(TagText.KEPT_COPY_OK))
        }
    }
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
 * ([TagLibrary.reconcile]). Full access only: a partial view never forgets anything; nothing is forgotten while a volume
 * that held tagged photos is not mounted, and a read with Trash but no library counts as a failed read.
 */
@Composable
@Suppress("ComposableNaming") // returns nothing, so the guidelines want a capital letter; the rename also changes its one caller in AppRoot.kt
fun rememberTagReconcile(vm: LibraryViewModel) {
    val store = rememberTagStore() ?: return
    LaunchedEffect(store, vm) {
        // The list and the volumes it was read with come as one value (like People): the guard below compares the two.
        // The read before the current one: a photo this app just deleted for good is in it, with its name, folder and size,
        // which is how clean-up knows an entry really is that photo and not another one that got its MediaStore id. Best effort:
        // the recently-deleted ids may already be gone (the albums hub clears them at its own pass); then the entry goes after
        // the usual grace instead.
        var current: List<MediaItem>? = null
        var before: List<MediaItem> = emptyList()
        combine(vm.confirmedLibrary, vm.trashed, vm.access) { confirmed, bin, access -> Triple(confirmed, bin, access) }.collectLatest { (confirmed, bin, access) ->
            if (confirmed == null || access != Access.FULL) return@collectLatest
            if (confirmed.items !== current) {
                before = current.orEmpty()
                current = confirmed.items
            }
            val deleted = TagLibrary.printsOf(OrganizeStores.recentlyDeleted.ids(), before)
            // Lets a reload settle: the library and Trash lists arrive one after the other.
            delay(RECONCILE_AFTER_MS)
            withContext(Dispatchers.Default) { store.reconcile(confirmed.items, bin, deleted, confirmed.volumes) }
        }
    }
}

private const val RECONCILE_AFTER_MS = 800L

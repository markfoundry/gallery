package com.markfoundry.gallery.ui.tags

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.TagStore

/**
 * Takes the tag [tagId] off [item] and returns what puts it back as the library is when it runs (so a rename or a
 * rating made meanwhile stays). Null when the tag was not on the photo. The Undo of the x on a tag chip.
 */
internal suspend fun TagStore.removeWithUndo(item: MediaItem, tagId: Long): (suspend () -> Unit)? {
    val undo = edit { it.removeTags(listOf(item), listOf(tagId)) }?.undo ?: return null
    return { edit { it.undo(undo) } }
}

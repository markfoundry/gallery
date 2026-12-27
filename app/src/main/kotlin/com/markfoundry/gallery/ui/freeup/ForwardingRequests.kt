package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.freeup.TrashRequests
import kotlinx.coroutines.Job

/**
 * The shell's Trash and Restore requests as they are at each call. A move is handed its requests once, and the activity it began in
 * can be made again before it ends (font size, language, density): a launcher of the old one answers nothing, so every call looks
 * for the ones the screen holds now. It passes each call on and adds nothing: what is asked, and when, is the engine's.
 */
internal class ForwardingRequests(private val current: () -> TrashRequests) : TrashRequests {
    override val answered: Int get() = current().answered

    override val unasked: Int get() = current().unasked

    override fun trash(items: List<MediaItem>): Job? = current().trash(items)

    override fun restore(items: List<MediaItem>): Job? = current().restore(items)
}

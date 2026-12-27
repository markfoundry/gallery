package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.actions.ProcessDialogs
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.freeup.TrashRequests
import kotlinx.coroutines.Job

/**
 * Who holds the shell's requests for the host. A screen hands them over with its own [take] token (one per composition, so two screens
 * of the same activity that share one shell never mistake each other's token for their own), and lets go with the same token: the
 * requests are released only if that token is still the one that holds them. Free up space and Freed up both hand over the shell's one
 * `MediaActions`: going from one to the other, the new screen takes the requests before the old one lets go, and going back the old one
 * lets go after the screen that came back has taken them, so a release that compared the requests themselves would clear the live ones.
 */
internal class RequestHolder(private val moveRuns: () -> Boolean = { false }) {
    @Volatile
    var current: TrashRequests = NoRequests
        private set

    @Volatile
    private var owner: Any? = null

    fun take(token: Any, requests: TrashRequests) {
        current = requests
        owner = token
    }

    /**
     * [token]'s screen is gone: its activity must not be kept alive by what it handed over. Another screen's requests stay. Nothing is
     * let go while the activity is being made again ([changingConfigurations]: a font or language change) or a move runs ([moveRuns]):
     * the next screen takes them over at once, and between the two a batch that finds none would send nothing.
     */
    fun release(token: Any, changingConfigurations: Boolean) {
        if (changingConfigurations || moveRuns()) return
        if (owner === token) {
            current = NoRequests
            owner = null
        }
    }
}

/**
 * Nothing to send a request through: a move that gets here sends nothing and says so. Its counts are the process's, as the real
 * requests' are, and each call counts as a request that could not be shown ([ProcessDialogs.UNASKED]), so the engine ends the move
 * as could not ask and never waits two minutes for an answer to a dialog that was not there.
 */
internal object NoRequests : TrashRequests {
    override val answered: Int get() = ProcessDialogs.ANSWERED.get()

    override val unasked: Int get() = ProcessDialogs.UNASKED.get()

    override fun trash(items: List<MediaItem>): Job? {
        ProcessDialogs.UNASKED.incrementAndGet()
        return null
    }

    override fun restore(items: List<MediaItem>): Job? {
        ProcessDialogs.UNASKED.incrementAndGet()
        return null
    }
}

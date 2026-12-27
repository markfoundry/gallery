package com.markfoundry.gallery.ui.freeup

import androidx.compose.runtime.RememberObserver
import com.markfoundry.gallery.actions.ProcessDialogs
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.freeup.TrashRequests
import kotlinx.coroutines.Job

/**
 * Who holds the shell's requests for the host. Each screen hands them over with its own [take] token (one per composition, so two
 * screens of the same activity that share one shell never mistake each other's token for their own) and lets go with the same token.
 * The holds are kept in the order they were taken: [current] is the latest hold that is still there, and the holds underneath come
 * back when it is let go. That is what navigation does: Free up space (A), Freed up on top of it (B), and Back before the transition
 * ends, when A's composition is kept and takes nothing again: B's release must leave A's requests as the live ones, not none.
 *
 * A release never drops [current] to [NoRequests] while the activity is being made again ([changingConfigurations]: a font or
 * language change) or a move runs ([moveRuns]): with no hold left, [current] stays as it was. That keeps one thing only: a new screen takes over at
 * once, and what is in use stays the object the move last looked up. It does not keep a dialog working: the old requests' launcher
 * (`rememberLauncherForActivityResult`) is unregistered with the old composition, so a batch sent through them in the gap cannot show
 * its dialog and the engine counts it as not asked, as it would through [NoRequests]. The token's own hold is removed either way, so
 * a gone activity's requests never come back as a hold underneath; until the next take or release [current] can still be them.
 */
internal class RequestHolder(private val moveRuns: () -> Boolean = { false }) {
    private val held = LinkedHashMap<Any, TrashRequests>()

    @Volatile
    var current: TrashRequests = NoRequests
        private set

    @Synchronized
    fun take(token: Any, requests: TrashRequests) {
        held.remove(token)
        held[token] = requests
        current = requests
    }

    @Synchronized
    fun release(token: Any, changingConfigurations: Boolean) {
        held.remove(token)
        // The latest hold left is the live one. Nothing is dropped to NoRequests in a configuration change or under a running move.
        val keep = changingConfigurations || moveRuns()
        current = held.values.lastOrNull() ?: if (keep) current else NoRequests
    }
}

/**
 * A screen's hold on the shell's requests, as Compose remembers it: taken the moment it is made (while the screen composes, so its
 * first read finds them), and let go when Compose forgets it (the screen left the composition) or abandons it (the composition was
 * thrown away before it was ever applied). A hold taken in a `remember` calculation and let go only from a committed effect would
 * stay in the holder when the composition is abandoned, and come back as [RequestHolder.current] from underneath later, keeping a
 * dead activity alive. The hold is its own token.
 */
internal class ShellHold(
    private val holder: RequestHolder,
    requests: TrashRequests,
    private val changingConfigurations: () -> Boolean,
) : RememberObserver {
    init {
        holder.take(this, requests)
    }

    override fun onRemembered() = Unit

    override fun onForgotten() = holder.release(this, changingConfigurations())

    override fun onAbandoned() = holder.release(this, changingConfigurations())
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

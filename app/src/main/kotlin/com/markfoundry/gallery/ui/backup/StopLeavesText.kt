package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteFacts
import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/**
 * What "Stop using this cloud" leaves undone of "Delete from cloud", said in its confirm: stopping drops the requests that were not sent yet (one
 * a run has started on may be applied already, and is not called dropped), and after it no run of this app erases anything in that cloud, so what
 * was deleted and not erased yet stays stored unless another device that uses the cloud erases it. Pure, so the words are tests.
 */
object StopLeavesText {
    private fun items(n: Int, locale: Locale) = SizeFormat.items(n, locale)

    fun unsent(n: Int, locale: Locale = Locale.getDefault()): String =
        "A request for ${items(n, locale)} (to delete, erase or put back) has not been sent to your cloud yet. It is dropped when you stop, and nothing of it is done."

    /** A run has started on these and has not settled them: the cloud may hold the change already. Never called "not sent" or "dropped". */
    fun begun(n: Int, locale: Locale = Locale.getDefault()): String =
        "A request for ${items(n, locale)} (to delete, erase or put back) was started and may be applied in your cloud already. Stopping does not take it back."

    /** Stored "unless": another device that uses the same cloud still erases what is due there. */
    fun held(n: Int, locale: Locale = Locale.getDefault()): String =
        "${items(n, locale)} you deleted from this cloud may not be erased yet. After you stop, this app erases nothing there: " +
            "${if (n == 1) "it stays" else "they stay"} stored, unless another phone or computer that uses this cloud erases ${if (n == 1) "it" else "them"}, " +
            "until you remove ${if (n == 1) "it" else "them"} with your provider's own tools."

    const val UNKNOWN = "If you deleted items from this cloud, some may not be erased yet. A request not sent yet is dropped, and one that was started may be applied already. " +
        "After you stop, this app erases nothing there: what is left stays stored, unless another phone or computer that uses this cloud erases it, " +
        "until you remove it with your provider's own tools."

    const val KEEP_USING = "To have the app erase them, keep using this cloud until they are erased."

    /**
     * The warning for [left] ([CloudDeleteFacts.left]): null when nothing waits and nothing deleted is left (no warning); the general words when
     * it could not be read (null and [known] false), since saying nothing would read as "nothing is left".
     */
    fun warning(left: CloudDeleteFacts.Left?, known: Boolean, locale: Locale = Locale.getDefault()): String? = when {
        left == null -> if (known) null else UNKNOWN
        left.nothing -> null
        else -> listOfNotNull(left.unsent.takeIf { it > 0 }?.let { unsent(it, locale) }, left.begun.takeIf { it > 0 }?.let { begun(it, locale) }, left.held.takeIf { it > 0 }?.let { held(it, locale) }, KEEP_USING).joinToString(" ")
    }
}

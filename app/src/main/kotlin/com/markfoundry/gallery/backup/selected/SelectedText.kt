package com.markfoundry.gallery.backup.selected

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.mediaSummary
import java.text.NumberFormat
import java.util.Locale

/** The words of "Back up" for a selection (docs/BACKUP_SELECTED.md, "Words for owner sign-off"). Counts only: never a name. */
object SelectedText {
    const val MENU = "Back up"

    /** The snackbar's action: it opens the Back up page. */
    const val OPEN = "View"
    const val NO_DESTINATION = "Choose where to back up first"
    const val NO_ROOM = "Not backed up. The phone has no room to keep the list. Free up some space and try again."
    const val CANNOT_RUN = "Not backed up. Backup cannot be used right now. Restart the app and try again."
    const val MOBILE_TITLE = "Use mobile data?"
    const val MOBILE_YES = "Use mobile data"
    const val MOBILE_NO = "Wait for Wi-Fi"
    const val CARD_TITLE = "Your selection"
    const val RETRY = "Retry"
    const val BACK_UP = "Back up"
    const val FORGET = "Remove from list"

    private fun what(s: Sorted, locale: Locale) = mediaSummary(s.photos, s.videos, NumberFormat.getIntegerInstance(locale))

    /** One line for the snackbar once the selection is in the set: what is backed up, then what was not taken and why. */
    fun started(go: AskPlan.Go, locale: Locale = Locale.getDefault()): String {
        val what = what(go.sorted, locale)
        val head = when {
            go.queued -> "$what will be backed up after the backup that is running"
            go.waitsForWifi -> "$what will be backed up on Wi-Fi"
            else -> "Backing up $what"
        }
        val rest = leftOut(go.sorted, locale)
        return if (rest.isEmpty()) head else "$head. " + rest.joinToString(" ")
    }

    /** Nothing went into the set. */
    fun nothing(s: Sorted, locale: Locale = Locale.getDefault()): String {
        val chosen = s.already.size + s.tooBig.size + s.refused.size
        if (chosen == s.already.size) return if (chosen == 1) "Already backed up" else "All ${count(chosen, locale)} are already backed up"
        if (chosen == 1) return "Not backed up. " + if (s.tooBig.isNotEmpty()) "It is too big for this destination." else oneRefusal(s.refused.values.first())
        return "Nothing to back up. " + leftOut(s, locale).joinToString(" ")
    }

    private fun oneRefusal(why: SelectedRefusal): String = when (why) {
        SelectedRefusal.COVERED -> "It is blurred: show it first."
        SelectedRefusal.IN_TRASH -> "It is in the Trash."
        SelectedRefusal.NOT_IN_LIBRARY -> "It was not saved to your library."
        SelectedRefusal.BACKUP_FOLDER -> "It is a copy in the backup's own folder."
        SelectedRefusal.DELETED_FROM_CLOUD -> "It was deleted from the cloud."
    }

    private fun count(n: Int, locale: Locale) = NumberFormat.getIntegerInstance(locale).format(n)

    private fun isAre(n: Int) = if (n == 1) "is" else "are"

    private fun wasWere(n: Int) = if (n == 1) "was" else "were"

    private fun leftOut(s: Sorted, locale: Locale): List<String> = buildList {
        val already = s.already.size
        if (already > 0) add("${count(already, locale)} ${wasWere(already)} already backed up.")
        for (why in SelectedRefusal.entries) {
            val n = s.refused.values.count { it == why }
            if (n == 0) continue
            val c = count(n, locale)
            add(
                when (why) {
                    SelectedRefusal.COVERED -> "$c ${isAre(n)} blurred and ${wasWere(n)} left out: show ${if (n == 1) "it" else "them"} first."
                    SelectedRefusal.IN_TRASH -> "$c ${isAre(n)} in the Trash and ${wasWere(n)} left out."
                    SelectedRefusal.NOT_IN_LIBRARY -> "$c ${wasWere(n)} not saved to your library and ${wasWere(n)} left out."
                    SelectedRefusal.BACKUP_FOLDER -> "$c ${isAre(n)} already ${if (n == 1) "a copy" else "copies"} in the backup's own folder."
                    SelectedRefusal.DELETED_FROM_CLOUD -> "$c ${wasWere(n)} deleted from the cloud and ${wasWere(n)} left out."
                },
            )
        }
        val tooBig = s.tooBig.size
        if (tooBig > 0) add("${count(tooBig, locale)} ${isAre(tooBig)} too big for this destination.")
    }

    /** The question asked once when a bucket's selection would go over mobile data: the size in words. */
    fun mobileBody(s: Sorted, locale: Locale = Locale.getDefault()): String =
        "The phone is on mobile data. Backing up ${what(s, locale)} sends about ${SizeFormat.bytes(s.bytes, locale)}."

    /** The card on the Back up page: one [line], and what its button does ([RETRY], [BACK_UP]) or null while the selection runs or waits its turn. */
    class Card(val line: String, val action: String?)

    /**
     * Null when nothing of the destination [target]'s selections waits or failed. [running]: a backup run is going; [queued]: backup work waits to
     * start. [parked]: the selection's work was ended because its files cannot finish in the background (`SelectedPark`). The run's own progress (N of M files) is the page's main card, as for any run.
     */
    fun card(set: SelectedSet, target: String, running: Boolean, queued: Boolean, locale: Locale = Locale.getDefault(), parked: Boolean = false): Card? {
        val rows = set.rowsOf(target)
        val waiting = rows.filter { it.failure == null && !it.uploaded }.map { it.item.mediaId }.distinct().size
        val notListed = rows.filter { it.uploaded }.map { it.item.mediaId }.distinct().size
        val failed = rows.filter { it.failure != null }.distinctBy { it.item.mediaId }
        if (waiting == 0 && failed.isEmpty() && notListed == 0) return null
        fun items(n: Int) = "${count(n, locale)} selected ${if (n == 1) "item" else "items"}"
        if (waiting > 0) {
            return when {
                running -> Card("Backing up your selection: ${count(waiting, locale)} to go", null)
                queued -> Card("${items(waiting)} ${isAre(waiting)} waiting to be backed up", null)
                // Its work was ended: what is left cannot finish in a backup in the background.
                parked -> Card(com.markfoundry.gallery.backup.BigFiles.pickedLine(waiting, locale), BACK_UP)
                else -> Card("${items(waiting)} ${isAre(waiting)} not backed up yet", BACK_UP)
            }
        }
        if (notListed > 0) {
            // Said before the failures: these are in the bucket and look backed up, and are not.
            return if (running || queued) {
                Card("Updating the cloud backup's list for ${items(notListed)}", null)
            } else if (target in set.unasked) {
                // Sent by a run that never got to ask the index (the app was closed under it): nothing is known to have failed.
                Card("${items(notListed)} ${isAre(notListed)} not backed up yet", BACK_UP)
            } else {
                Card("${items(notListed)} ${wasWere(notListed)} sent, but the cloud backup's list of files could not be updated. Not backed up yet: a restore would not find ${if (notListed == 1) "it" else "them"}.", RETRY)
            }
        }
        val reasons = SelectedFailure.entries.mapNotNull { why ->
            val n = failed.count { it.failure == why }
            if (n == 0) null else count(n, locale) + " " + when (why) {
                SelectedFailure.NOT_COPIED -> "could not be copied"
                SelectedFailure.TOO_BIG -> "${isAre(n)} too big for this destination"
                SelectedFailure.GONE -> "${isAre(n)} no longer on this phone"
            }
        }
        return Card("${items(failed.size)} ${wasWere(failed.size)} not backed up: ${reasons.joinToString(", ")}", RETRY)
    }
}

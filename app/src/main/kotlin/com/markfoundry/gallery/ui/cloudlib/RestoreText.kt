package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreNetwork
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/** All the words of the restore sheet and card (design 1 C and D). Counts only: no name, folder or id is ever spelt out. */
object RestoreText {
    // The sheet: two plain lines first, the rest behind "More details".
    const val IN_SHORT = "They go back to the folders they came from. Nothing is replaced."
    const val MORE_DETAILS = "More details"
    const val WHERE = "They go back to the folders they came from. A folder Android does not let an app write goes to Pictures/Restored, in a folder of the same name."
    const val LEFT_OUT = "Files already on this phone are left out, checked by their content."
    const val NOTHING_REPLACED = "Nothing on this phone is replaced. Nothing in the cloud changes."
    const val NETWORK_RULE = "Needs Wi-Fi, or turn on mobile data above."
    const val KEEP_OPEN = "Keep the app open until it starts; it goes on when you leave."
    const val CHECKING = "Checking what is on this phone"
    const val NOTHING = "There is nothing to restore here."
    const val ALL_HERE = "Everything you chose is already on this phone. Nothing to restore."
    const val RESTORE = "Restore"
    const val CANCEL = "Cancel"
    const val STOP = "Stop"
    const val PARTIAL_ACCESS = "Allow access to all photos first, so the app can tell what is on this phone already."
    const val NO_LOCATION_ACCESS = "Allow photo locations first, so photos are compared as the camera saved them."
    const val BACKUP_RUNNING = "A backup is going. Stop it, or wait until it ends."
    const val RESTORE_RUNNING = "A restore is going already. Its card shows how far it is."
    const val UNAVAILABLE = "Restore cannot be used right now. Restart the app and try again."

    // At the tap: nothing is queued when the restore could not start now.
    const val ON_MOBILE_DATA = "This phone is on mobile data. Connect to Wi-Fi, or turn on Use mobile data for this restore. Nothing was queued."
    const val OFFLINE_NOW = "This phone is offline. Connect it to the internet first. Nothing was queued."
    const val SETTINGS_UNREADABLE = "Your cloud's settings on this phone could not be read just now. Nothing was queued; tap Restore again."

    /** The card's Continue on a network the restore may not use: it stays as it is, and says why. */
    const val CONTINUE_ON_MOBILE_DATA = "This phone is on mobile data, and this restore was not allowed to use it. Connect to Wi-Fi to go on."
    const val CONTINUE_OFFLINE = "This phone is offline. Connect it to the internet to go on."

    /**
     * The words for why a restore cannot start or go on now ([RestoreQueue.networkNow]: the network against the sheet's switch or the restore's own),
     * or null when it may. [atStart]: the sheet's Restore; else the card's Continue or Try again.
     */
    fun network(refusal: RestoreNetwork?, atStart: Boolean): String? = when (refusal) {
        null -> null
        RestoreNetwork.NEEDS_UNMETERED -> if (atStart) ON_MOBILE_DATA else CONTINUE_ON_MOBILE_DATA
        RestoreNetwork.OFFLINE -> if (atStart) OFFLINE_NOW else CONTINUE_OFFLINE
    }

    /** The destination does not open as the restore's run would open it ([why]: the backup's refusal; null: its saved settings could not be read). */
    fun cannotBegin(why: CloudWhy?): String = why?.let { "${CloudLibraryText.refusedTitle(it)}. Nothing was queued." } ?: SETTINGS_UNREADABLE

    /** "Restore 120 photos and videos (3.4 GB)", "Restore 1 photo (3.1 MB)", "Restore 3 videos (140 MB)". */
    fun title(photos: Int, videos: Int, bytes: Long, locale: Locale = Locale.getDefault()): String {
        val what = when {
            photos > 0 && videos > 0 -> "${SizeFormat.count(photos + videos, locale)} photos and videos"
            videos > 0 -> if (videos == 1) "1 video" else "${SizeFormat.count(videos, locale)} videos"
            else -> if (photos == 1) "1 photo" else "${SizeFormat.count(photos, locale)} photos"
        }
        return "Restore $what" + if (bytes > 0) " (${SizeFormat.bytes(bytes, locale)})" else ""
    }

    /** "6 of these are already on this phone and are left out." */
    fun alreadyHereOfChosen(alreadyHere: Int, locale: Locale = Locale.getDefault()): String =
        if (alreadyHere == 1) "1 of these is already on this phone and is left out." else "${SizeFormat.count(alreadyHere, locale)} of these are already on this phone and are left out."

    fun needs(bytes: Long, freeBytes: Long, locale: Locale = Locale.getDefault()): String = "Needs ${SizeFormat.bytes(bytes, locale)}. ${SizeFormat.bytes(freeBytes, locale)} free."

    fun noRoom(bytes: Long, freeBytes: Long, locale: Locale = Locale.getDefault()): String =
        "Needs ${SizeFormat.bytes(bytes, locale)}, ${SizeFormat.bytes(freeBytes, locale)} free. Choose fewer, or free up space first."

    fun mobileData(bytes: Long, locale: Locale = Locale.getDefault()): String =
        "Use mobile data for this restore" + if (bytes > 0) " (about ${SizeFormat.bytes(bytes, locale)})" else ""

    fun refusal(refusal: RestoreRefusal, check: RestoreCheck, locale: Locale = Locale.getDefault()): String = when (refusal) {
        RestoreRefusal.PARTIAL_ACCESS -> PARTIAL_ACCESS
        RestoreRefusal.NO_LOCATION_ACCESS -> NO_LOCATION_ACCESS
        RestoreRefusal.NO_ROOM -> noRoom(check.bytes, check.freeBytes, locale)
        RestoreRefusal.BACKUP_RUNNING -> BACKUP_RUNNING
        RestoreRefusal.RESTORE_RUNNING -> RESTORE_RUNNING
        RestoreRefusal.UNAVAILABLE -> UNAVAILABLE
    }

    // The card.
    const val CONTINUE = "Continue"
    const val CLEAR = "Clear"
    const val CLEAR_ASK_TITLE = "Clear this restore?"
    const val CLEAR_ASK_BODY = "Files restored so far stay on this phone. Files not finished yet are deleted, and the rest is not restored. Nothing in the cloud changes."
    /** Clear's answer when the run did not stop: nothing was cleared (the words of setup and Stop using too). */
    const val DID_NOT_STOP = "The restore did not stop. Try again."
    const val SHOW_THEM = "Show them"
    const val TRY_AGAIN = "Try again"
    const val OPEN_BACKUP = "Open Back up"
    const val BAD_ANSWERS = "This cloud's answers cannot be used to restore files."

    /** "1.1 of 3.4 GB" when both are in one unit, "640 MB of 3.4 GB" when not. */
    fun progressOf(done: Long, total: Long, locale: Locale = Locale.getDefault()): String {
        val a = SizeFormat.bytes(done, locale)
        val b = SizeFormat.bytes(total, locale)
        val unit = b.substringAfterLast(' ')
        return if (a.endsWith(" $unit")) "${a.removeSuffix(" $unit")} of $b" else "$a of $b"
    }

    /** "Restoring 34 of 120 (1.1 of 3.4 GB)". */
    fun going(state: RestoreState, locale: Locale = Locale.getDefault()): String =
        "Restoring ${SizeFormat.count(state.restored, locale)} of ${SizeFormat.count(state.total, locale)}" +
            if (state.bytesTotal > 0) " (${progressOf(state.bytesDone, state.bytesTotal, locale)})" else ""

    fun alreadyHere(count: Int, locale: Locale = Locale.getDefault()): String = "${SizeFormat.count(count, locale)} already on this phone"

    fun inTrash(count: Int, locale: Locale = Locale.getDefault()): String =
        (if (count == 1) "1 is in Trash on this phone" else "${SizeFormat.count(count, locale)} are in Trash on this phone") + ", left out. Restoring from Trash is the better way back."

    /** Of the files restored, those whose own date the phone did not let be set (one with no date inside it shows the day of the restore). */
    fun datesNotKept(count: Int, locale: Locale = Locale.getDefault()): String = "The original date of ${SizeFormat.count(count, locale)} could not be kept."

    fun left(count: Int, locale: Locale = Locale.getDefault()): String = "${SizeFormat.count(count, locale)} left."

    fun pausedNetwork(state: RestoreState, locale: Locale = Locale.getDefault()): String =
        "Paused: the ${if (state.allowMetered) "connection" else "Wi-Fi"} went away. ${left(state.left, locale)}"

    fun pausedSystem(state: RestoreState, locale: Locale = Locale.getDefault()): String =
        "Paused: Android allows long transfers about 6 hours a day, or the app was closed. ${left(state.left, locale)}"

    /** A backup got in first (the two never run together): nothing was read. */
    fun pausedBackup(state: RestoreState, locale: Locale = Locale.getDefault()): String =
        "Paused: a backup got in first. Tap Continue when it is done. ${left(state.left, locale)}"

    /** The phone could not say what is on it (MediaStore did not answer, or photo or location access changed): nothing was skipped or restored on a guess. */
    fun cannotTell(state: RestoreState, locale: Locale = Locale.getDefault()): String =
        "Paused: the phone did not answer, or access to photos or their locations changed. Tap Continue to try again. ${left(state.left, locale)}"

    fun noRoomStopped(needBytes: Long, locale: Locale = Locale.getDefault()): String =
        if (needBytes > 0) "Stopped: this phone needs ${SizeFormat.bytes(needBytes, locale)} more for the next file." else "Stopped: this phone needs more free space for the next file."

    fun stopped(state: RestoreState, locale: Locale = Locale.getDefault()): String =
        "Stopped. Restored ${SizeFormat.count(state.restored, locale)} of ${SizeFormat.count(state.total, locale)}."

    /** With no count ([RestoreState.total] 0): the saved queue could not be read, so how many are left is not said. */
    fun refused(why: CloudWhy?, state: RestoreState, locale: Locale = Locale.getDefault()): String =
        "Stopped. " + (why?.let { CloudLibraryText.refusedTitle(it) } ?: "The cloud cannot be used now") + "." + if (state.total > 0) " ${left(state.left, locale)}" else ""

    fun badAnswers(state: RestoreState, locale: Locale = Locale.getDefault()): String = "Stopped. $BAD_ANSWERS ${left(state.left, locale)}"

    /** The end: "Restored 114. 6 were already on this phone." or, with failures, what could not be restored and why. */
    fun done(state: RestoreState, locale: Locale = Locale.getDefault()): String {
        val restored = SizeFormat.count(state.restored, locale)
        val here = state.alreadyHere
        val failed = state.failedCount
        if (failed == 0) {
            val head = if (state.restored == 0) "Nothing was restored." else "Restored $restored."
            return if (here > 0) "$head ${SizeFormat.count(here, locale)} ${if (here == 1) "was" else "were"} already on this phone." else head
        }
        val head = if (here > 0) "Restored $restored, ${alreadyHere(here, locale)}." else "Restored $restored."
        return "$head ${SizeFormat.count(failed, locale)} could not be restored: ${reasons(state.failed, locale)}."
    }

    /** "2 are damaged in the bucket, 1 is missing, 1 could not be written" (the reasons with a count, in this order). */
    fun reasons(failed: Map<RestoreWhy, Int>, locale: Locale = Locale.getDefault()): String = RestoreWhy.entries.mapNotNull { why ->
        val n = failed[why] ?: 0
        if (n <= 0) return@mapNotNull null
        val count = SizeFormat.count(n, locale)
        when (why) {
            RestoreWhy.DAMAGED -> "$count ${if (n == 1) "is" else "are"} damaged in the cloud"
            RestoreWhy.MISSING -> "$count ${if (n == 1) "is" else "are"} missing"
            RestoreWhy.DELETED_FROM_BACKUP -> "$count ${if (n == 1) "was" else "were"} deleted from the cloud"
            RestoreWhy.NOT_WRITTEN -> "$count could not be written"
        }
    }.joinToString(", ")

    /**
     * What TalkBack is told: while going, the headline changes only every 10% (so the live region speaks at the start, every 10% and at the end, not on
     * every file); in any other state, the headline itself (an error or an end is spoken once, when the state changes).
     */
    fun spoken(state: RestoreState, headline: String): String =
        if (state.status == RestoreStatus.GOING) "Restoring, ${percent(state) / 10 * 10} percent" else headline

    /** 0 to 100: by bytes when the total is known, else by the items looked at. */
    fun percent(state: RestoreState): Int = when {
        state.bytesTotal > 0 -> ((state.bytesDone.coerceIn(0, state.bytesTotal) * 100) / state.bytesTotal).toInt()
        state.total > 0 -> (((state.total - state.left).coerceIn(0, state.total) * 100L) / state.total).toInt()
        else -> 0
    }
}

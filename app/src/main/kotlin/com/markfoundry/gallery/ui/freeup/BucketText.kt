package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.freeup.BucketCopies
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.KeptReason
import com.markfoundry.gallery.freeup.MoveEnd
import java.util.Locale

/**
 * The words of Free up space when the backup goes to a bucket (docs/CLOUD_DELETE.md 13.2), UK English: the same screens as for a drive
 * ([FreeUpText] has the rest), with the bucket's own lines. Pure, so each one is a test.
 */
object BucketText {
    private fun n(count: Int, locale: Locale) = SizeFormat.count(count, locale)

    // ---- 1. Choose ----

    const val LEAD = "Removes photos and videos from this phone that are safely in your bucket. They stay in your backup."

    /** "1,240 items, 18.2 GB can be checked". */
    fun canBeChecked(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.items(count, locale)}, ${SizeFormat.bytes(bytes, locale)} can be checked"

    const val CHECK_BUTTON = "Check with your bucket"
    const val CHECK_NOTE = "Uses an unmetered network. Nothing is removed in this step."

    /** The age choice: "Older than 30 days" (7, 30, 90 or 365 days; never under 7). */
    fun ageTitle(days: Int): String = "Older than ${FreeUpText.ageLabel(days)}"

    const val INCLUDE_FAVOURITES = "Include favourites"
    const val INCLUDE_FAVOURITES_BODY = "Off: favourites stay on this phone."
    const val INCLUDE_PRIVATE = "Include private folders"
    const val INCLUDE_PRIVATE_BODY = "Off: photos in private folders stay on this phone."

    /** "Nothing to free up. Every item on this phone is newer than 30 days, not backed up yet, or kept by your choices." */
    fun nothingToFree(ageDays: Int): String =
        "Nothing to free up. Every item on this phone is newer than ${FreeUpText.lastDays(ageDays)}, not backed up yet, or kept by your choices."

    const val NOTHING_BACKED_UP = "Nothing on this phone is in your bucket yet."
    const val NOTHING_MORE = "Nothing more to free up. What was in your bucket has left this phone already."

    /** A row of what stays, with its count: the reason first, as 13.2 names it. */
    fun kept(reason: KeptReason, count: Int, ageDays: Int, locale: Locale = Locale.getDefault()): String = "${keptReason(reason, ageDays)}: ${n(count, locale)}"

    /** The reason an item stays at Choose, as 13.2 names it. */
    fun keptReason(reason: KeptReason, ageDays: Int): String = when (reason) {
        KeptReason.NOT_CHOSEN -> "Not in the folders or kinds you chose"
        KeptReason.RECENT -> "Newer than ${FreeUpText.lastDays(ageDays)}"
        KeptReason.CHANGED_TODAY -> "Changed in the last day"
        KeptReason.NOT_BACKED_UP_AS_NOW -> NOT_BACKED_UP_YET
        KeptReason.CHANGED_SINCE_BACKUP -> CHANGED_SINCE
        KeptReason.FAVOURITE -> "Favourite"
        KeptReason.PRIVATE_FOLDER -> "In a private folder"
        KeptReason.ID_DATA -> "In an album, tagged or dated in Photos"
        KeptReason.IN_USE -> "In use by another change"
        KeptReason.RECOVERY_COPY -> "Left by an interrupted change: look at it first"
        KeptReason.VAULT -> "Waiting to be added to the Vault"
        KeptReason.PARTNER_KEPT -> "Kept with the photo it goes with"
        KeptReason.IN_PROGRESS -> "Already moving, in Trash or freed"
        KeptReason.SHARES_A_COPY -> "Identical to another photo with the same copy in your bucket"
        // Never for a bucket (the rules skip them); said plainly if a record from a drive is ever counted here.
        KeptReason.SAME_VOLUME, KeptReason.COPY_JUST_WRITTEN -> COULD_NOT_CHECK
    }

    const val NOT_BACKED_UP_YET = "Not backed up yet"
    const val CHANGED_SINCE = "Changed since it was backed up"
    const val NOT_SAME = "The copy in the bucket is not the same file"
    const val COULD_NOT_CHECK = "Could not be checked with the bucket"
    const val NO_CHECKSUM = "Its backup entry has no checksum yet"

    /** Kept with this word: a deletion from the backup (format 2). This version pauses instead, so it is not seen yet. */
    const val DELETED = "Deleted from backup"

    // ---- 2. Check ----

    /** "Checking 212 of 1,240 with your bucket". */
    fun checking(done: Int, total: Int, locale: Locale = Locale.getDefault()): String =
        if (total <= 0) "Getting ready" else "Checking ${n(done.coerceIn(0, total), locale)} of ${n(total, locale)} with your bucket"

    /** How a check that ended away from a finished result reads, for the ends that are the bucket's own; null for the rest. */
    fun checkEnded(end: CheckEnd?, checked: Int, locale: Locale = Locale.getDefault()): String? = when (end) {
        CheckEnd.DESTINATION_GONE ->
            "Stopped: the phone left Wi-Fi or your bucket did not answer. ${if (checked == 1) "1 item was" else "${n(checked, locale)} items were"} checked. Connect to Wi-Fi to go on."
        CheckEnd.DESTINATION_CHANGED -> "The backup's bucket or its key changed. Check again."
        else -> null
    }

    // ---- 3. Result ----

    /** "1,198 items (17.6 GB) are verified in your bucket.": one sentence, so a screen reader says the two numbers together. */
    fun verified(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.items(count, locale)} (${SizeFormat.bytes(bytes, locale)}) ${if (count == 1) "is" else "are"} verified in your bucket."

    /** "42 kept". */
    fun keptCount(count: Int, locale: Locale = Locale.getDefault()): String = "${n(count, locale)} kept"

    /** The reason a checked item stays (a check's own), as 13.2 names it. */
    fun why(w: FreeUpWhy): String = when (w) {
        FreeUpWhy.NOT_BACKED_UP_AS_NOW, FreeUpWhy.PHOTO_CHANGED -> CHANGED_SINCE
        FreeUpWhy.COPY_MISSING -> NOT_BACKED_UP_YET
        FreeUpWhy.COPY_DIFFERENT -> NOT_SAME
        FreeUpWhy.COPY_NOT_CHECKED, FreeUpWhy.SAME_VOLUME -> COULD_NOT_CHECK
        FreeUpWhy.NO_CHECKSUM -> NO_CHECKSUM
        FreeUpWhy.PHOTO_NOT_READ -> "Could not be read on this phone"
        FreeUpWhy.ALREADY_IN_TRASH -> "Already in Trash"
        FreeUpWhy.GONE -> "No longer on this phone"
        FreeUpWhy.CHANGED_WHILE_MOVED -> "Changed while it was moved"
        FreeUpWhy.TAKEN_BACK -> "Put back"
    }

    /** A kept reason as a row of the result: its words and its count, one button (13.2, TalkBack). */
    fun keptRow(w: FreeUpWhy, count: Int, locale: Locale = Locale.getDefault()): String = "${why(w)}: ${n(count, locale)}"

    const val RECOVERY_CODE = "To see them on a new phone you need your recovery code."

    /** The Move button: "Move 1,198 to Trash". */
    fun moveButton(count: Int, locale: Locale = Locale.getDefault()): String = "Move ${n(count, locale)} to Trash"

    const val NOTHING_VERIFIED = "No item could be verified in your bucket, so nothing can be moved."

    fun moveBody(): String =
        "They leave this phone and stay in your backup. Android keeps them in Trash for 30 days, and Put them back brings them back. " +
            "Your bucket is looked at again just before and after each batch of 200."

    // ---- 4. Done ----

    const val DONE = "Moved to Trash. Android empties Trash after 30 days. To get the space now, delete them in Trash."

    /** After the move, some copies were gone from the bucket (an erase on another device in between): put exactly those back. */
    fun goneAfterMove(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) {
            "1 of these is no longer in your bucket as it was checked, so it has no copy there now. Put it back on this phone."
        } else {
            "${n(count, locale)} of these are no longer in your bucket as they were checked, so they have no copy there now. Put them back on this phone."
        }

    /** How a move that ended on the bucket's account reads; null for the ends a drive and a bucket share. */
    fun moveEnded(end: MoveEnd): String? = when (end) {
        MoveEnd.DESTINATION_GONE -> "Your bucket could not be reached over Wi-Fi just now, so nothing more was moved."
        MoveEnd.DESTINATION_CHANGED -> "Your bucket cannot be checked now, so nothing was moved. Check again to see why."
        else -> null
    }

    // ---- Refusals before anything starts ----

    const val BACKUP_RUNNING = "A backup is running. Try again when it has finished."
    const val OFFLINE = "Connect to Wi-Fi to check with your bucket"
    const val LIST_DAMAGED = "Free up space is paused: part of your backup's list cannot be read."
    const val REPOSITORY_DAMAGED = "Free up space is paused: your backup's own files in the bucket are missing or damaged. Back up once to repair them, then try again."
    const val UNREACHABLE = "Could not reach your bucket. Try again in a moment."
    const val CANNOT_USE = "Your bucket cannot be used now. Open Back up to see why."

    /** The refusal's words for a bucket, or null when a drive's say it (photo access, photo locations, the Vault). */
    fun refusal(r: FreeUpRefusal): String? = when (r) {
        FreeUpRefusal.BACKUP_RUNNING -> BACKUP_RUNNING
        FreeUpRefusal.BUCKET_OFFLINE -> OFFLINE
        FreeUpRefusal.BUCKET_LIST_DAMAGED -> LIST_DAMAGED
        FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED -> REPOSITORY_DAMAGED
        FreeUpRefusal.BUCKET_UNREACHABLE -> UNREACHABLE
        FreeUpRefusal.CLOUD_DESTINATION -> CANNOT_USE
        FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_NEWER_FORMAT, FreeUpRefusal.BUCKET_OTHER_BACKUP ->
            BucketCopies.words(r) ?: CANNOT_USE
        else -> null
    }
}

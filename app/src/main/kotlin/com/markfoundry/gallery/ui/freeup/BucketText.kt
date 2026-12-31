package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Trash
import com.markfoundry.gallery.freeup.AfterLookCount
import com.markfoundry.gallery.freeup.CheckMethod
import com.markfoundry.gallery.freeup.FreeUpLimits
import com.markfoundry.gallery.freeup.LookAgain
import com.markfoundry.gallery.freeup.BucketCopies
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpSummary
import com.markfoundry.gallery.freeup.FreeUpTrashText
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.KeptReason
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import java.time.ZoneId
import java.util.Locale

/**
 * The words of Free up space when the backup goes to a bucket (sealed-bucket/spec/CLOUD_DELETE.md 13.2), UK English: the same screens as for a drive
 * ([FreeUpText] has the rest), with the bucket's own lines. Pure, so each one is a test.
 */
object BucketText {
    private fun n(count: Int, locale: Locale) = SizeFormat.count(count, locale)

    // ---- 1. Choose ----

    const val LEAD = "Removes photos and videos from this phone that are safely in your cloud. They stay in your backup."

    /** "1,240 items, 18.2 GB can be checked". */
    fun canBeChecked(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.items(count, locale)}, ${SizeFormat.bytes(bytes, locale)} can be checked"

    const val CHECK_BUTTON = "Check with your cloud"
    /** Wi-Fi only (an unmetered network): there is no mobile data ask, and a drop mid read-back files nothing for that copy. */
    const val CHECK_NOTE = "Uses Wi-Fi only, never mobile data. If Wi-Fi drops while a copy is read back, the check stops and that copy is not counted as checked. Nothing is removed in this step."

    /** What the check will download to read each copy back, said before it starts: "The check will download about 1.2 GB from your bucket." */
    fun download(bytes: Long, locale: Locale = Locale.getDefault()): String =
        "The check will download about ${SizeFormat.bytes(bytes, locale)} from your cloud to read the copies back."

    /** The size over which a video is spot-checked, in the app's own size words. */
    fun wholeUpTo(locale: Locale = Locale.getDefault()): String = SizeFormat.bytes(BucketCopies.readBack(inFull = false).wholeUpTo, locale)

    /** Items read back by their first and last parts only (Check videos in full is off): by size, so a big image too. */
    fun spotChecked(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) {
            "1 item over ${wholeUpTo(locale)} is spot-checked: its start and end are read back. Turn on Check videos in full to read it whole."
        } else {
            "${n(count, locale)} items over ${wholeUpTo(locale)} are spot-checked: their start and end are read back. Turn on Check videos in full to read them whole."
        }

    const val CHECK_VIDEOS_IN_FULL = "Check videos in full"

    /** The choice of how a check proves a copy: the full read-back (the default) or the Quick check. */
    const val CHECK_METHOD = "How to check"

    fun checkMethodLabel(method: CheckMethod): String = when (method) {
        CheckMethod.FULL -> "Full"
        CheckMethod.QUICK -> "Quick"
    }

    fun checkMethodBody(method: CheckMethod): String = when (method) {
        CheckMethod.FULL -> "Full: reads every copy back from your cloud."
        CheckMethod.QUICK -> "Quick: asks your cloud for each copy's size and checksum, and reads a few back."
    }

    /**
     * Under the Check button with the Quick check chosen: how many copies it takes on the cloud's word ([quick]) and how many it
     * reads back as a full check does ([full]: no record of their upload to compare with), and what happens when a read-back is wrong.
     */
    fun quickNote(quick: Int, full: Int, locale: Locale = Locale.getDefault()): String = listOfNotNull(
        when (quick) {
            0 -> null
            1 -> "Quick check: your cloud is asked for the size and checksum of 1 copy, and it is read back too."
            else -> "Quick check: your cloud is asked for the size and checksum of ${n(quick, locale)} copies. About 1 in ${FreeUpLimits.QUICK_WINDOW} of them is read back. If one of those does not match, the Quick check stops and the items still on this phone are checked as a full check does."
        },
        when (full) {
            0 -> null
            1 -> "1 item has no record the Quick check can use, so it is checked as a full check does."
            else -> "${n(full, locale)} items have no record the Quick check can use, so they are checked as a full check does."
        },
    ).joinToString(" ")

    /**
     * After a Quick check that stopped itself, said with the check's end whatever that end was (done, stopped, the cloud gone): the
     * choice is Full again, nothing it passed counts, and what was moved before is as it was. It promises no read that may not have run.
     */
    const val QUICK_DROPPED = "The Quick check stopped itself: a copy read back from your cloud did not match this phone's file, or could not be read. " +
        "How to check is on Full again, and nothing the Quick check passed counts as checked now. " +
        "Items still on this phone are checked as a full check does: check again if this check did not finish. " +
        "Items already in Trash were not checked again."

    /**
     * Items the last check did not read in full: such a read runs only while the check shows its notification, to its end (Android did not
     * allow that, or the check was restarted too often). Said the same either way.
     */
    fun waitingLong(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) {
            "1 item over ${wholeUpTo(locale)} was not read in full yet: a read that long runs only while the check shows its notification, until it ends. Check again with this screen open."
        } else {
            "${n(count, locale)} items over ${wholeUpTo(locale)} were not read in full yet: a read that long runs only while the check shows its notification, until it ends. Check again with this screen open."
        }

    /** The switch's line: the size is the spot-check's. */
    val CHECK_VIDEOS_IN_FULL_BODY: String get() = "Off: an item over ${wholeUpTo()} (a video, mostly) is spot-checked at its start and end. On: all of it is read back."

    /** The age choice: "Older than 30 days" (7, 30, 90 or 365 days; never under 7). */
    fun ageTitle(days: Int): String = "Older than ${FreeUpText.ageLabel(days)}"

    const val INCLUDE_FAVOURITES = "Include favourites"
    const val INCLUDE_FAVOURITES_BODY = "Off: favourites stay on this phone."
    const val INCLUDE_PRIVATE = "Include private folders"
    const val INCLUDE_PRIVATE_BODY = "Off: photos in private folders stay on this phone."

    /** "Nothing to free up. Every item on this phone is newer than 30 days, not backed up yet, or kept by your choices." */
    fun nothingToFree(ageDays: Int): String =
        "Nothing to free up. Every item on this phone is newer than ${FreeUpText.lastDays(ageDays)}, not backed up yet, or kept by your choices."

    const val NOTHING_BACKED_UP = "Nothing on this phone is in your cloud yet."
    const val NOTHING_MORE = "Nothing more to free up. What was in your cloud has left this phone already."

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
        KeptReason.ID_DATA -> "In an album, tagged or dated in ${AppInfo.NAME}"
        KeptReason.IN_USE -> "In use by another change"
        KeptReason.RECOVERY_COPY -> "Left by an interrupted change: look at it first"
        KeptReason.VAULT -> "Waiting to be added to the Vault"
        KeptReason.PARTNER_KEPT -> "Kept with the photo it goes with"
        KeptReason.IN_PROGRESS -> "Already moving, in Trash or freed"
        KeptReason.SHARES_A_COPY -> "Identical to another photo with the same copy in your cloud"
        // Never for a bucket (the rules skip them); said plainly if a record from a drive is ever counted here.
        KeptReason.SAME_VOLUME, KeptReason.COPY_JUST_WRITTEN -> COULD_NOT_CHECK
    }

    const val NOT_BACKED_UP_YET = "Not backed up yet"
    const val CHANGED_SINCE = "Changed since it was backed up"
    const val NOT_SAME = "The copy in the cloud is not the same file"

    /** Not one of 13.2's words: a file the ledger counts as backed up whose copy the bucket does not have now. */
    const val NOT_FOUND = "Not found in your cloud"
    const val COULD_NOT_CHECK = "Could not be checked with your cloud"
    const val NO_CHECKSUM = "Its backup copy cannot be checked yet"

    /** Kept with this word: a deletion from the backup (format 2). This version pauses instead, so it is not seen yet. */
    const val DELETED = "Deleted from backup"

    // ---- 2. Check ----

    /** "Checking 212 of 1,240 with your bucket". */
    fun checking(done: Int, total: Int, locale: Locale = Locale.getDefault()): String =
        if (total <= 0) "Getting ready" else "Checking ${n(done.coerceIn(0, total), locale)} of ${n(total, locale)} with your cloud"

    /** How a check that ended away from a finished result reads, for the ends that are the bucket's own; null for the rest. */
    fun checkEnded(end: CheckEnd?, checked: Int, locale: Locale = Locale.getDefault()): String? = when (end) {
        CheckEnd.DESTINATION_GONE ->
            "Stopped: the phone left Wi-Fi or your cloud did not answer. ${if (checked == 1) "1 item was" else "${n(checked, locale)} items were"} checked. Connect to Wi-Fi to go on."
        CheckEnd.DESTINATION_CHANGED -> "The backup's cloud or its key changed. Check again."
        else -> null
    }

    // ---- 3. Result ----

    /** "1,198 items (17.6 GB) are verified in your bucket.": one sentence, so a screen reader says the two numbers together. */
    fun verified(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "${SizeFormat.items(count, locale)} (${SizeFormat.bytes(bytes, locale)}) ${if (count == 1) "is" else "are"} verified in your cloud."

    /** "42 kept". */
    fun keptCount(count: Int, locale: Locale = Locale.getDefault()): String = "${n(count, locale)} kept"

    /** The reason a checked item stays (a check's own), as 13.2 names it. */
    fun why(w: FreeUpWhy): String = when (w) {
        FreeUpWhy.NOT_BACKED_UP_AS_NOW, FreeUpWhy.PHOTO_CHANGED -> CHANGED_SINCE
        // The ledger counts it as backed up: its copy is what is not there.
        FreeUpWhy.COPY_MISSING -> NOT_FOUND
        FreeUpWhy.COPY_DIFFERENT -> NOT_SAME
        FreeUpWhy.COPY_NOT_CHECKED, FreeUpWhy.SAME_VOLUME -> COULD_NOT_CHECK
        FreeUpWhy.NO_CHECKSUM -> NO_CHECKSUM
        FreeUpWhy.PHOTO_NOT_READ -> "Could not be read on this phone"
        FreeUpWhy.ALREADY_IN_TRASH -> "Already in Trash"
        FreeUpWhy.GONE -> "No longer on this phone"
        FreeUpWhy.CHANGED_WHILE_MOVED -> "Changed while it was moved"
        FreeUpWhy.TAKEN_BACK -> "Put back"
        FreeUpWhy.CHANGED_THEN_TRASHED -> FreeUpText.CHANGED_THEN_TRASHED
    }

    /** A kept reason as a row of the result: its words and its count, one button (13.2, TalkBack). */
    fun keptRow(w: FreeUpWhy, count: Int, locale: Locale = Locale.getDefault()): String = "${why(w)}: ${n(count, locale)}"

    const val RECOVERY_CODE = "To see them on a new phone you need your recovery code."

    /** The Move button: "Move 1,198 to Trash". */
    fun moveButton(count: Int, locale: Locale = Locale.getDefault()): String = "Move ${n(count, locale)} to Trash"

    const val NOTHING_VERIFIED = "No item could be verified in your cloud, so nothing can be moved."

    /**
     * The confirm: where they go and how to undo it, where they stay, then what was checked ([checkedWith] as for a drive): of [verified],
     * what was read whole and what was spot-checked ([spot]), as each record says ([FreeUpSummary.verifiedSpot]), never one phrase for all.
     */
    fun moveBody(checkedWith: FreeUpOptions? = null, verified: Int = 0, spot: Int = 0, locale: Locale = Locale.getDefault(), quick: Int = 0): String = listOf(
        "They go to Trash for ${Trash.RETENTION_DAYS} days. Until Trash is emptied you can put them back.",
        "They stay in your backup. $RECOVERY_CODE",
        listOfNotNull(
            readBackLine(verified, spot, locale, quick),
            "Your cloud is looked at again just before and after each request.",
            FreeUpText.includes(checkedWith),
        ).joinToString(" "),
    ).joinToString("\n\n")

    /** How far the copies to move were read back: whole (every byte matched this phone's file), or spot-checked, said as it is. */
    fun readBackLine(verified: Int, spot: Int, locale: Locale = Locale.getDefault(), quick: Int = 0): String {
        val whole = (verified - spot - quick).coerceAtLeast(0)
        // Those the Quick check took are never said to have been read back.
        val quickLine = when {
            quick <= 0 -> null
            quick == 1 -> "1 was checked by the Quick check: your cloud reported its copy with the size and checksum recorded at backup, and this phone's file matched that record. It was not read back."
            else -> "${n(quick, locale)} were checked by the Quick check: your cloud reported each copy with the size and checksum recorded at backup, and this phone's file matched that record. They were not read back."
        }
        val wholeLine = when {
            spot <= 0 && quick <= 0 -> "Each one was read back from your cloud in full and matched this phone's file."
            whole == 0 -> null
            whole == 1 -> "1 was read back from your cloud in full and matched this phone's file."
            else -> "${n(whole, locale)} were read back from your cloud in full and matched this phone's file."
        }
        val spotLine = when {
            spot <= 0 -> null
            spot == 1 -> "1 item over ${wholeUpTo(locale)} was spot-checked: its start and end were read back and matched this phone's file there, and the fingerprint your backup recorded matched the whole file. Its middle was not read."
            else -> "${n(spot, locale)} items over ${wholeUpTo(locale)} were spot-checked: their start and end were read back and matched this phone's file there, and the fingerprint your backup recorded matched each whole file. Their middle was not read."
        }
        return listOfNotNull(wholeLine, spotLine, quickLine).joinToString(" ")
    }

    /**
     * The counts of what a move left alone, as a drive's ([FreeUpText.leftLines]), with a bucket's words for a copy not as checked at
     * the last look: gone, or another length or `ETag` (written again since its read-back, or a provider whose looks tag it apart).
     */
    fun leftLines(r: MoveResult, locale: Locale = Locale.getDefault()): List<String> = buildList {
        addAll(FreeUpText.leftLines(r.copy(copyMissing = 0), "", locale))
        val n = r.copyMissing
        if (n == 1) add("1 stays on this phone: at the last look, its copy in your cloud was gone or had changed since it was checked.")
        if (n > 1) add("${n(n, locale)} stay on this phone: at the last look, their copies in your cloud were gone or had changed since they were checked.")
    }

    // ---- 4. Done ----

    const val DONE = "Moved to Trash. Android empties Trash after 30 days. To get the space now, delete them in Trash."

    /**
     * "your bucket", or, when some of them ([elsewhere]) were moved against a bucket or key the backup no longer uses (a drive now, no
     * backup, another bucket), the bucket it was or they were backed up to: true of the backup's own bucket too.
     */
    private fun bucketOf(one: Boolean, elsewhere: Boolean): String = when {
        !elsewhere -> "your cloud"
        one -> "the cloud it was backed up to"
        else -> "the cloud they were backed up to"
    }

    /**
     * After the move, some copies were gone from the bucket (an erase on another device in between): put exactly those back.
     * [elsewhere]: some of them are of a bucket or key the backup no longer uses ([bucketOf]).
     */
    fun goneAfterMove(count: Int, locale: Locale = Locale.getDefault(), elsewhere: Boolean = false): String =
        if (count == 1) {
            "1 of these has no copy in ${bucketOf(true, elsewhere)} as it was checked: the copy is gone, or changed since. Put it back on this phone."
        } else {
            "${n(count, locale)} of these have no copy in ${bucketOf(false, elsewhere)} as they were checked: the copies are gone, or changed since. Put them back on this phone."
        }

    /** [goneAfterMove] on a page with no move's list above it. */
    fun goneInTrash(count: Int, locale: Locale = Locale.getDefault(), elsewhere: Boolean = false): String =
        if (count == 1) {
            "1 photo in Trash has no copy in ${bucketOf(true, elsewhere)} as it was checked: the copy is gone, or changed since. Put it back on this phone."
        } else {
            "${n(count, locale)} photos in Trash have no copy in ${bucketOf(false, elsewhere)} as they were checked: the copies are gone, or changed since. Put them back on this phone."
        }

    /** What "Put them back" for the photos whose copy was gone did: how many are back, and what is still in Trash. */
    fun goneBack(back: Int, left: Int, busy: Boolean, locale: Locale = Locale.getDefault()): String = when {
        busy -> "Free up space is busy. Try again in a moment."
        left > 0 -> "${n(back, locale)} put back. ${n(left, locale)} ${if (left == 1) "is" else "are"} still in Trash: tap again, or Restore ${if (left == 1) "it" else "them"} in Trash."
        back == 1 -> "1 is back on this phone."
        else -> "${n(back, locale)} are back on this phone."
    }

    /** How a move that ended on the bucket's account reads; null for the ends a drive and a bucket share. */
    fun moveEnded(r: MoveResult): String? {
        // Earlier batches of this move may be in Trash: never "nothing was moved" then.
        val nothing = if (r.moved > 0) "nothing more was moved" else "nothing was moved"
        return when (r.end) {
            MoveEnd.DESTINATION_GONE -> "Your cloud could not be reached over Wi-Fi just now, so $nothing."
            MoveEnd.DESTINATION_CHANGED -> "Your cloud cannot be checked now, so $nothing. Check again to see why."
            else -> null
        }
    }

    /**
     * Photos in Trash whose copy could not be looked at in the bucket after their move (no Wi-Fi then, the bucket did not answer): said on
     * every page that is not busy, with no invitation to delete, until a look has been made; with Look again and Put them back.
     * [elsewhere] of them were moved against a bucket or key the backup no longer uses: all of them, and no look from here can help.
     */
    fun notLookedAfter(count: Int, locale: Locale = Locale.getDefault(), elsewhere: Int = 0): String {
        val one = count == 1
        val head = if (one) "1 photo in Trash could not be looked at in ${bucketOf(true, elsewhere > 0)} after its move"
        else "${n(count, locale)} photos in Trash could not be looked at in ${bucketOf(false, elsewhere > 0)} after their move"
        val copies = if (one) "its copy is" else "their copies are"
        val them = if (one) "it" else "them"
        if (elsewhere > 0 && elsewhere >= count) {
            return "$head, and your backup no longer uses that cloud or key, so whether $copies still there cannot be told from here. Put $them back on this phone."
        }
        return "$head, so whether $copies still there is not known. Look again on Wi-Fi, or put $them back on this phone."
    }

    // ---- The list of what was kept ("Show them") ----

    const val KEPT_TITLE = "Kept on this phone"

    /** A kept row's button words ("Show them" says the same of the whole list). */
    const val KEPT_OPEN = "Show"
    const val KEPT_BODY = "These stay on this phone. Free up space moves only what it verified in your cloud."

    // ---- The Cleanup card ----

    /** The card's line for a bucket: a drive's, but for the check, for what can be checked and for the [copyGone] photos to put back. */
    fun cardStatus(
        checking: Pair<Int, Int>?,
        checkedBytes: Long,
        inTrashBytes: Long,
        offerBytes: Long,
        locale: Locale = Locale.getDefault(),
        copyGone: Int = 0,
        notLookedAfter: Int = 0,
        goneElsewhere: Int = 0,
        notLookedElsewhere: Int = 0,
    ): String? = when {
        checking != null -> "Checking with your cloud: ${n(checking.first, locale)} of ${n(checking.second, locale)}"
        // Photos in Trash whose copy was gone after their move, or not looked at since: never "Delete those photos in Trash".
        copyGone > 0 || notLookedAfter > 0 -> trashCardLine(copyGone, notLookedAfter, locale, goneElsewhere, notLookedElsewhere)
        checkedBytes <= 0 && inTrashBytes <= 0 && offerBytes > 0 -> "About ${SizeFormat.bytes(offerBytes, locale)} is in your cloud. Check it to free the space."
        else -> FreeUpText.cardStatus(null, checkedBytes, inTrashBytes, 0L, locale)
    }

    /**
     * What "Look again" came to: what it found, or why it could not look, in its own words (busy, the network, the bucket's answer). An
     * answer no later look can change (the list damaged, another key, consent off) says so and points at Put them back.
     */
    fun lookedAgain(r: LookAgain, locale: Locale = Locale.getDefault()): String = when {
        r.count != null -> looked(r.count, locale)
        r.busy -> "Free up space is busy with your cloud. Look again when it has finished."
        r.noRoom -> "This phone has no room to save what the look found. Free some space, then look again."
        r.refusal == null || r.refusal == FreeUpRefusal.BUCKET_OFFLINE -> "Your cloud could not be looked at now. Look again later, on Wi-Fi."
        r.refusal == FreeUpRefusal.BUCKET_UNREACHABLE -> "Could not reach your cloud. Look again in a moment."
        else -> "${refusal(r.refusal) ?: CANNOT_USE} Whether their copies are still there cannot be told now: put them back to keep them on this phone."
    }

    /** What a look found, a sentence for each part. Never vouches for one not looked at. */
    private fun looked(r: AfterLookCount, locale: Locale): String {
        fun are(count: Int) = if (count == 1) "is" else "are"
        val only = r.gone == 0 && r.pending == 0 && r.elsewhere == 0
        return listOfNotNull(
            "${n(r.gone, locale)} ${if (r.gone == 1) "has" else "have"} no copy in your cloud as checked.".takeIf { r.gone > 0 },
            when {
                r.there == 0 -> null
                only -> if (r.there == 1) "Its copy is in your cloud." else "Their copies are in your cloud."
                else -> "${n(r.there, locale)} ${are(r.there)} in your cloud."
            },
            "${n(r.pending, locale)} could still not be looked at. Look again later, on Wi-Fi.".takeIf { r.pending > 0 },
            "${n(r.elsewhere, locale)} ${if (r.elsewhere == 1) "was" else "were"} moved against a cloud or key your backup no longer uses, so ${if (r.elsewhere == 1) "it" else "they"} cannot be looked at. Put ${if (r.elsewhere == 1) "it" else "them"} back to keep ${if (r.elsewhere == 1) "it" else "them"} on this phone."
                .takeIf { r.elsewhere > 0 },
        ).joinToString(" ").ifEmpty { "Nothing is left to look at." }
    }

    /**
     * The card's line for photos in Trash a bucket's look after their move found gone ([copyGone]) or could not make ([notLookedAfter]),
     * whatever the backup goes to now; null when there are none. [goneElsewhere], [notLookedElsewhere]: of those, the ones of a bucket
     * or key the backup no longer uses ([bucketOf]); when every one not looked at is, no look from here can help, so it says put back.
     */
    fun trashCardLine(copyGone: Int, notLookedAfter: Int, locale: Locale = Locale.getDefault(), goneElsewhere: Int = 0, notLookedElsewhere: Int = 0): String? = when {
        copyGone == 1 -> "1 photo in Trash has no copy in ${bucketOf(true, goneElsewhere > 0)} as it was checked. Open to put it back."
        copyGone > 1 -> "${n(copyGone, locale)} photos in Trash have no copy in ${bucketOf(false, goneElsewhere > 0)} as they were checked. Open to put them back."
        notLookedAfter > 0 -> {
            val one = notLookedAfter == 1
            val them = if (one) "it" else "them"
            val open = if (notLookedElsewhere >= notLookedAfter) "put $them back" else "look again or put $them back"
            "${if (one) "1 photo" else "${n(notLookedAfter, locale)} photos"} in Trash could not be looked at in ${bucketOf(one, notLookedElsewhere > 0)} after ${if (one) "its" else "their"} move. Open to $open."
        }
        else -> null
    }

    /** [trashCardLine] of [s], every count of it. */
    fun trashCardLine(s: FreeUpSummary, locale: Locale = Locale.getDefault()): String? =
        trashCardLine(s.copyGone, s.notLookedAfter, locale, s.goneElsewhere, s.notLookedElsewhere)

    // ---- Freed up ----

    const val FREED_SECTION = "In your cloud"

    /** " on <day>" or " between <day> and <day>" for [checked]; "" when no record says. */
    private fun onDays(checked: LongRange?, zone: ZoneId, locale: Locale): String {
        val first = checked?.let { FreeUpText.dayYear(it.first / 1000, zone, locale) } ?: return ""
        val last = FreeUpText.dayYear(checked.last / 1000, zone, locale)
        return if (first == last) " on $first" else " between $first and $last"
    }

    const val FREED_OTHER_SECTION = "In the cloud they were backed up to"

    /** Freed up's line for photos freed against a bucket, or a key, the backup no longer uses: a past check there, and no look from here. */
    fun freedElsewhere(checked: LongRange?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), quick: Int = 0): String =
        listOfNotNull(
            "They were ${if (quick > 0) "checked" else "verified"} in the cloud they were backed up to${onDays(checked, zone, locale)}.",
            quickHow(quick, locale),
            "Your backup no longer uses that cloud or key, so this phone cannot look at them.",
        ).joinToString(" ")

    /**
     * For [quick] freed photos that went on a Quick check: what that check did, so no line says their copies were verified (read
     * back). Null when none did.
     */
    private fun quickHow(quick: Int, locale: Locale): String? = when {
        quick <= 0 -> null
        quick == 1 -> "For 1 of them the check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
        else -> "For ${n(quick, locale)} of them the check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
    }

    const val FREED_OTHER_HOW =
        "A photo still in Trash comes back with Restore in Trash. A photo already emptied from Trash is only in that cloud, under the key it was backed up with: this phone cannot restore it now."

    /** Where the photos freed against a bucket are: in it, as last verified, and what a new phone needs. */
    fun freedOnlyCopy(checked: LongRange?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), notLookedAfter: Int = 0, quick: Int = 0): String {
        val on = onDays(checked, zone, locale)
        val verified = if (quick > 0) "checked" else "verified"
        // Some whose copy could not be looked at after their move: a past check is all that is said, never "they are in your bucket".
        if (notLookedAfter > 0) return listOfNotNull("They were $verified in your cloud$on.", quickHow(quick, locale), notLookedSince(notLookedAfter, locale), RECOVERY_CODE).joinToString(" ")
        return listOfNotNull("They are in your cloud${if (on.isEmpty()) "" else ", $verified$on"}.", quickHow(quick, locale), RECOVERY_CODE).joinToString(" ")
    }

    private fun notLookedSince(count: Int, locale: Locale): String =
        if (count == 1) "The copy of 1 of them could not be looked at after its move." else "The copies of ${n(count, locale)} of them could not be looked at after their move."

    /** Freed up's line for photos freed against the backup's bucket when it cannot be used now ([refusal], why): a past check there, and that. */
    fun freedRefused(checked: LongRange?, refusal: FreeUpRefusal, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), notLookedAfter: Int = 0, quick: Int = 0): String =
        listOfNotNull(
            "They were ${if (quick > 0) "checked" else "verified"} in your cloud${onDays(checked, zone, locale)}.",
            quickHow(quick, locale),
            notLookedSince(notLookedAfter, locale).takeIf { notLookedAfter > 0 },
            FreeUpTrashText.bucketCannotBeUsed(refusal),
        ).joinToString(" ")

    const val FREED_REFUSED_HOW =
        "A photo still in Trash comes back with Restore in Trash. A photo already emptied from Trash comes back from the Cloud library once your cloud can be used again, if your backup still uses the key it was backed up under: pick it and use Restore."

    const val FREED_GONE_SECTION = "Not in your cloud"

    /** Freed up's line for photos emptied from Trash whose copy was not found in the bucket after their move. */
    fun freedGone(count: Int): String =
        if (count == 1) "Its copy was not found in your cloud after it was moved to Trash, and it was then emptied from Trash."
        else "Their copies were not found in your cloud after they were moved to Trash, and they were then emptied from Trash."

    const val FREED_GONE_HOW = "They cannot be restored from your cloud or from this phone."

    const val FREED_HOW_TO_GET_BACK =
        "A photo still in Trash comes back with Restore in Trash. A photo already emptied from Trash comes back from the Cloud library: pick it and use Restore."

    const val FREED_WHAT_IS_LOST =
        "A restored photo goes back to the folder it came from as a new item. The picture, and the date and place saved inside the file, are the same. " +
            "It is not in its old albums, has no tags and is not a favourite."

    // ---- Refusals before anything starts ----

    const val BACKUP_RUNNING = "A backup is running. Try again when it has finished."
    const val OFFLINE = "Connect to Wi-Fi to check with your cloud"
    const val LIST_DAMAGED = "Free up space is paused: part of your backup's list cannot be read."
    const val REPOSITORY_DAMAGED = "Free up space is paused: your backup's own files in the cloud are missing or damaged. Back up once to repair them, then try again."
    const val UNREACHABLE = "Could not reach your cloud. Try again in a moment."
    const val CANNOT_USE = "Your cloud cannot be used now. Open Backup to see why."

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

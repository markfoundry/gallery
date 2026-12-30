package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import java.util.Locale

/** Every word of "Send" from the Cloud library (docs/CLOUD_SEND.md, "Words for sign-off"). */
object CloudSendText {
    const val SEND = "Send"
    const val CHECKING = "Checking"
    const val SEND_ANYWAY = "Send anyway"
    const val CANCEL = "Cancel"
    const val CLOSE = "Close"
    const val KEEP_OPEN = "Keep the app open until the share sheet shows."
    const val NOTHING_SENT = "Nothing was sent."
    const val NO_SHEET = "The share sheet could not be opened. $NOTHING_SENT"
    const val OFFLINE_ONE = "The phone is offline. Connect to the internet to send this. $NOTHING_SENT"
    const val OFFLINE_MANY = "The phone is offline. Connect to the internet to send these. $NOTHING_SENT"
    const val UNREACHABLE = "Could not reach the bucket. $NOTHING_SENT"
    const val LEFT = "The app left the screen before the share sheet opened. $NOTHING_SENT"
    const val REFUSED = "The bucket cannot be used now. Open Back up to see why. $NOTHING_SENT"
    const val WRONG_CODE = "This does not open with the recovery code on this phone: the bucket holds another backup. $NOTHING_SENT"
    const val DAMAGED_ONE = "This copy does not pass its check. It may be damaged, or not from this backup. $NOTHING_SENT"
    const val DAMAGED_MANY = "One of these does not pass its check. It may be damaged, or not from this backup. $NOTHING_SENT"
    const val MISSING_ONE = "This file is not in the bucket any more. $NOTHING_SENT"
    const val MISSING_MANY = "One of these is not in the bucket any more. $NOTHING_SENT"
    const val PRIVATE_PAGE = "This item is private. Show it first, then send it."
    const val PRIVATE_TILE = "This item is private. Open it and show it, then send it from there."
    const val PRIVATE_TILES = "These items are private. Open one and show it, then send it from there."
    const val NONE_LEFT = "None of these can be sent."

    /**
     * The question on mobile data: "Up to 120 MB over mobile data. Send anyway?" The size is the most that would be fetched (what Saved copies
     * keeps of it is not), so it is never said as what will be.
     */
    fun askMobileData(bytes: Long, locale: Locale = Locale.getDefault()): String = "Up to ${SizeFormat.bytes(bytes, locale)} over mobile data. Send anyway?"

    /** The sheet's title: "Send 1 photo", "Send 3 items". */
    fun title(choice: SendChoice): String {
        val n = choice.items.size
        val videos = choice.items.count { it.isVideo }
        return when {
            n == 0 -> SEND
            n == 1 -> if (videos == 1) "Send 1 video" else "Send 1 photo"
            videos == 0 -> "Send $n photos"
            videos == n -> "Send $n videos"
            else -> "Send $n items"
        }
    }

    /** The line under the bar while copies are made: "Getting 2 of 3: 48 MB of 120 MB". One item says what it is. */
    fun getting(step: SendStep.Getting, locale: Locale = Locale.getDefault()): String {
        val sizes = "${SizeFormat.bytes(step.doneBytes, locale)} of ${SizeFormat.bytes(step.totalBytes, locale)}"
        return if (step.count == 1) "Getting this ${if (step.isVideo) "video" else "photo"}: $sizes" else "Getting ${step.index} of ${step.count}: $sizes"
    }

    /**
     * What TalkBack says for the same line: "Getting 2 of 3". It changes only with the item, so it is said once for each and not at every tick; the
     * bar beside it carries the percent.
     */
    fun gettingSpoken(step: SendStep.Getting): String =
        if (step.count == 1) "Getting this ${if (step.isVideo) "video" else "photo"}" else "Getting ${step.index} of ${step.count}"

    /** 0 to 1 for the bar. */
    fun fraction(step: SendStep.Getting): Float = if (step.totalBytes <= 0) 0f else (step.doneBytes.coerceIn(0, step.totalBytes).toFloat() / step.totalBytes)

    /**
     * Over the limit of one send: nothing is fetched. The numbers are what the send would hold (private and missing items are left out before
     * it is counted, so it is not called what was chosen). One item over the size has nothing fewer to choose: it is restored and shared from Photos.
     */
    fun overLimit(choice: SendChoice, limit: SendLimit, locale: Locale = Locale.getDefault(), onPhone: Boolean = false): String {
        val one = choice.items.singleOrNull()
        return if (one != null) {
            // [onPhone]: the same file is on this phone already, so there is nothing to restore.
            "One send takes up to ${SizeFormat.bytes(limit.bytes, locale)}, and this ${if (one.isVideo) "video" else "photo"} is ${SizeFormat.bytes(one.sizeBytes, locale)}. " +
                if (onPhone) "It is on this phone: share it from Photos." else "Restore it to this phone and share it from there."
        } else {
            "One send takes up to ${limit.items} items and ${SizeFormat.bytes(limit.bytes, locale)}. This one would be ${choice.items.size} items, ${SizeFormat.bytes(choice.bytes, locale)}. Choose fewer and send again."
        }
    }

    /** Not enough free space for the copies: said before anything is fetched, or when the phone filled meanwhile. */
    fun noRoom(needBytes: Long, count: Int, locale: Locale = Locale.getDefault()): String =
        "Not enough free space on this phone to get ${if (count == 1) "this" else "these"} ready" +
            (if (needBytes > 0) " (needs about ${SizeFormat.bytes(needBytes, locale)} more). " else ". ") + NOTHING_SENT

    /** Private items left out of a send that goes on: said with the share sheet. */
    fun privateLeftOut(count: Int): String =
        if (count == 1) "1 private item was left out. Open it and show it to send it." else "$count private items were left out. Open one and show it to send it."

    /** Nothing of the choice can be sent. */
    fun nothing(choice: SendChoice): String = when {
        // A covered page can be shown where it is; a grid tile cannot, so the grid says where to go.
        choice.privateLeftOut == 1 && choice.lostLeftOut == 0 -> if (choice.onPage) PRIVATE_PAGE else PRIVATE_TILE
        choice.privateLeftOut > 0 && choice.lostLeftOut == 0 -> PRIVATE_TILES
        choice.lostLeftOut == 1 && choice.privateLeftOut == 0 -> CloudViewerText.MISSING
        else -> NONE_LEFT
    }

    /** Why a send of [choice] that began stopped. */
    fun failed(why: OpenWhy, refused: CloudWhy?, needBytes: Long, choice: SendChoice, locale: Locale = Locale.getDefault()): String =
        failed(why, refused, needBytes, choice.items.size, locale)

    /** [count]: how many items it was making ready. */
    fun failed(why: OpenWhy, refused: CloudWhy?, needBytes: Long, count: Int, locale: Locale = Locale.getDefault()): String = when (why) {
        OpenWhy.OFFLINE -> if (count == 1) OFFLINE_ONE else OFFLINE_MANY
        // Never said: the model asks the mobile data question for this one ([SendStep.AskMobileData]). Here so the answer is whole.
        OpenWhy.NEEDS_METERED -> REFUSED
        OpenWhy.UNREACHABLE -> UNREACHABLE
        OpenWhy.DAMAGED -> if (count == 1) DAMAGED_ONE else DAMAGED_MANY
        OpenWhy.MISSING -> if (count == 1) MISSING_ONE else MISSING_MANY
        OpenWhy.NO_ROOM -> noRoom(needBytes, count, locale)
        OpenWhy.BAD_ANSWERS -> "${CloudViewerText.BAD_ANSWERS} $NOTHING_SENT"
        OpenWhy.CLOSED -> LEFT
        OpenWhy.REFUSED -> when (refused) {
            null -> REFUSED
            CloudWhy.WRONG_CODE -> WRONG_CODE
            CloudWhy.NO_CONNECTION -> UNREACHABLE
            // The backup's own title for the reason (the key, connections turned off, another backup), as the Cloud library says it.
            else -> "${CloudLibraryText.refusedTitle(refused).trimEnd('.')}. $NOTHING_SENT"
        }
    }
}

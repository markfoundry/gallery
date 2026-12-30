package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry
import com.markfoundry.sealedbucket.backup.cloud.share.ShareFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The words of the share sheet and of Your links (sealed-bucket/spec/WEB_SHARING.md sections 3, 4 and 7, read line by line). Pure, so the wording is tested: it makes
 * promises about what a link gives away and to whom.
 */
object ShareWords {
    const val TITLE = "Share link"
    const val WORKS_FOR = "Link works for"
    const val CUSTOM = "Custom"
    const val HOURS = "Hours"
    const val DAYS = "Days"
    const val HOW_MANY = "How many"
    const val NOT_A_NUMBER = "Type a whole number, 1 or more."
    const val TITLE_FIELD = "Title (optional)"
    const val TITLE_HINT = "Shown at the top of the page the link opens."
    const val CREATE = "Create link"
    const val STOP = "Stop"
    const val CANCEL = "Cancel"
    const val CLOSE = "Close"
    const val TRY_AGAIN = "Try again"
    const val COPY = "Copy"
    const val SHARE = "Share"
    const val COPIED = "Copied"
    const val MADE = "Your link"
    const val NO_EXPIRY_LINE = "Works until you cancel it."
    const val USE_MOBILE_DATA = "Use mobile data"

    /** Section 7, word for word: what whoever has the link gets. */
    const val WHO_GETS = "Whoever has the link gets the original files, with their names and dates and, if a photo or a video holds one, the place it was taken, and can keep them."

    /** Section 3: the sheet and the links page say anyone with the whole link can open the items and pass it on. */
    const val FORWARD = "Anyone who has the whole link can open these items and send the link on."

    /** Section 4: what a presigned address shows its holder (never the application key), and section 2: a tier 1 link cannot be cancelled early. */
    const val TIER_ONE = "Made without your share service, this link cannot be cancelled early, and whoever opens it can see your bucket's address and name, " +
        "its folder and your key ID (never the application key)."

    const val TIER_TWO = "Made through your share service: you can cancel it at any time in Back up photos > Share links."

    const val NO_SITE_TITLE = "Set up your share site first"
    const val NO_SITE_BODY = "A link opens on a site of your own. Add its address in Back up photos > Share links."
    const val OPEN_BACKUP = "Open Back up photos"
    const val NONE_IN_BUCKET = "None of these items are in the bucket, so there is nothing to share."
    const val NOT_LISTED = "The link was made, but it could not be added to Your links on this phone. Copy it now."
    const val NO_SESSION = "The bucket cannot be read just now, so no link was made. Try again."

    fun choiceLabel(choice: ShareExpiry.Fixed): String = when (choice) {
        ShareExpiry.Fixed.HOUR_1 -> "1 hour"
        ShareExpiry.Fixed.HOURS_8 -> "8 hours"
        ShareExpiry.Fixed.DAY_1 -> "1 day"
        ShareExpiry.Fixed.DAYS_7 -> "7 days"
        ShareExpiry.Fixed.DAYS_30 -> "30 days"
        ShareExpiry.Fixed.DAYS_90 -> "90 days"
        ShareExpiry.Fixed.YEAR_1 -> "1 year"
        ShareExpiry.Fixed.NEVER -> "No expiry"
    }

    /** The title field's line: what it is for, and how much of the longest title the creator takes is used. */
    fun titleHint(length: Int): String = "$TITLE_HINT $length of ${ShareManifest.MAX_TITLE} characters."

    /** The custom field's bounds for [tier]: a whole hour (the smallest unit, past every tier's shortest) to the tier's longest. */
    fun customBounds(tier: ShareTier): String = "From 1 hour to ${ShareExpiry.maxMinutes(tier) / (24 * 60)} days."

    /** A custom time longer than the tier allows. */
    fun tooLong(tier: ShareTier): String =
        if (tier == ShareTier.PRESIGNED) "A link without your share service works for at most 7 days." else "A link works for at most 365 days, or choose No expiry."

    /** The line under the choice: the exact moment it stops, in the phone's time zone ("Stops working on Thu 31 Dec at 10:30"), with the year when it is not this one. */
    fun endLine(endMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        if (endMs == 0L) NO_EXPIRY_LINE else "Stops working on ${moment(endMs, nowMs, zone, locale)}"

    /** "Thu 31 Dec at 10:30", or "Fri 31 Dec 2027 at 10:30" when [ms] is not in the year of [nowMs]. */
    fun moment(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val at = Instant.ofEpochMilli(ms).atZone(zone)
        val day = if (at.year == Instant.ofEpochMilli(nowMs).atZone(zone).year) "EEE d MMM" else "EEE d MMM yyyy"
        return DateTimeFormatter.ofPattern(day, locale).format(at) + " at " + DateTimeFormatter.ofPattern("HH:mm", locale).format(at)
    }

    /** Items from private folders ask first, with a count. */
    fun privateAsk(privateCount: Int, total: Int): String = when {
        total == 1 -> "This item is from a private folder. Share it?"
        privateCount == 1 -> "1 of these items is from a private folder. Share it?"
        privateCount == total -> "These $total items are from private folders. Share them?"
        else -> "$privateCount of these items are from a private folder. Share them?"
    }

    fun privateConfirm(privateCount: Int): String = if (privateCount == 1) "Share it" else "Share them"

    /** A selection of more than [max] items, said plainly. */
    fun tooMany(count: Int, max: Int): String = "A link holds at most $max items, and $count are chosen. Choose fewer and try again."

    /** "Sharing 3 photos and 1 video" over the choices. */
    fun what(photos: Int, videos: Int): String = "Sharing " + kinds(photos, videos)

    /** "3 photos, 1 video", "1 photo", "2 videos". */
    fun kinds(photos: Int, videos: Int): String = listOfNotNull(
        photos.takeIf { it > 0 }?.let { if (it == 1) "1 photo" else "$it photos" },
        videos.takeIf { it > 0 }?.let { if (it == 1) "1 video" else "$it videos" },
    ).joinToString(", ").ifEmpty { "No items" }

    fun working(done: Int, total: Int): String = "Reading the items: $done of $total"

    /** Why a link was not made, in plain words (section 7: "The bucket could not be reached."). */
    fun failed(e: ShareFailed): String = when (e.why) {
        OpenWhy.OFFLINE -> "The phone is offline. Connect to the internet and try again."
        OpenWhy.NEEDS_METERED -> "The phone is on mobile data. Making a link reads a little from the bucket for each item."
        OpenWhy.UNREACHABLE -> "The bucket could not be reached. Try again."
        OpenWhy.REFUSED -> (e.refused ?: CloudWhy.NO_SECRETS).let { "${CloudLibraryText.refusedTitle(it)}. ${CloudLibraryText.refusedBody(it)}" }
        OpenWhy.MISSING -> e.missing.size.let { n -> if (n == 1) "1 of these items is not in the bucket any more. Try again to share the others without it." else "$n of these items are not in the bucket any more. Try again to share the others without them." }
        OpenWhy.DAMAGED -> e.damaged.size.let { n -> if (n == 1) "1 of these items does not pass its check in the bucket. Try again to share the others without it." else "$n of these items do not pass their check in the bucket. Try again to share the others without them." }
        OpenWhy.BAD_ANSWERS -> "This bucket's answers cannot be used to make a link. Try again later."
        OpenWhy.CLOSED -> "Stopped. No link was made."
        OpenWhy.NO_ROOM -> COULD_NOT
    }

    const val COULD_NOT = "The link could not be made. Try again."

    /** The share service's reason, inside a sentence. */
    fun serviceReason(why: ServiceWhy): String = when (why) {
        ServiceWhy.NOT_ALLOWED -> "connecting to it is off"
        ServiceWhy.NO_TOKEN -> "no owner token is saved"
        ServiceWhy.UNREACHABLE -> "it could not be reached"
        ServiceWhy.NOT_A_SERVICE -> "its address did not answer as a share service"
        ServiceWhy.TOKEN_REFUSED -> "it refused the owner token"
        ServiceWhy.ID_EXISTS -> "it already had a link with that name"
        ServiceWhy.INVALID -> "it did not accept the link"
        ServiceWhy.SERVICE_ERROR -> "it had a problem"
        ServiceWhy.STOPPED -> "it was stopped"
        ServiceWhy.RETRY -> "it asked to try again in a moment, more than once"
    }

    /** A tier 2 registration that failed: a tier 1 link is offered, never made silently, and it says it cannot be cancelled early. */
    fun fallBackOffer(why: ServiceWhy, endMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "Your share service did not take the link: ${serviceReason(why)}. You can make a link without it instead. It works until ${moment(endMs, nowMs, zone, locale)} " +
            "(at most 7 days) and cannot be cancelled early."

    const val FALL_BACK = "Make it without the service"
}

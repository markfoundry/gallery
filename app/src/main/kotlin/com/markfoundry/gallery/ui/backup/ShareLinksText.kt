package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.ui.cloudlib.ShareWords
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareState
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import java.time.ZoneId
import java.util.Locale

/** The share site as the links page needs it: never the token itself. */
data class SiteFacts(val viewer: String, val host: String, val hasToken: Boolean, val serviceReady: Boolean)

/**
 * The words and rules of Back up photos > Share links and its share site (sealed-bucket/spec/WEB_SHARING.md section 7). Pure, so the wording and what can be cancelled are
 * tested: a tier 1 link cannot be cancelled early, and a tier 2 one only through the service it was registered with, consented now.
 */
object ShareLinksText {
    const val TITLE = "Share links"
    const val ROW_SUMMARY = "Links you made from the Cloud library, and your share site"
    const val EMPTY = "Links you make in the Cloud library are listed here."

    /** The links page's note: no items are on screen, so it speaks of a link's own. */
    const val FORWARD = "Anyone who has a whole link can open its items and send the link on."
    const val UNREADABLE = "The list of links on this phone cannot be read, so links you make now are not listed. Links you made still work until they end. Start a new list to list the links you make from now on."
    const val START_OVER = "Start a new list"
    const val START_OVER_TITLE = "Start a new list?"
    const val START_OVER_BODY = "Links you made before will no longer be listed here. They keep working until they end. This cannot be undone."
    const val STARTED_OVER = "A new list is started. Links you made before still work until they end."
    const val NO_KEYS = "Your cloud's key cannot be opened on this phone, so its links cannot be listed."

    /** The library that opens the list cannot be loaded: not a lost key, and not an empty list. */
    const val UNUSABLE = "Share links cannot be used right now. Restart the app and try again."
    const val SITE_ROW = "Share site"
    const val SITE_NONE = "Not set up. A link opens on a site of your own: add its address."
    const val YOUR_LINKS = "Your links"
    const val COPY = "Copy link"
    const val CANCEL_LINK = "Cancel link"
    const val REMOVE = "Remove from list"
    const val CANCEL_ALL = "Cancel all links"
    const val KEEP = "Keep"
    const val CANCEL = "Cancel"
    const val CANCELLED = "Cancelled. The link no longer opens; a page that is already open may keep working for a few minutes."
    const val CANCELLED_ALL = "Cancelled. The links of your share service no longer open; a page that is already open may keep working for a few minutes."
    const val LIST_NOT_UPDATED = "Your share service cancelled it, but the list on this phone could not be updated, so it may still show as live."
    const val STOPPED = "Stopped before your share service answered, so it may not be cancelled. Try again to be sure."
    const val NOT_DONE = "Not done: the list of links on this phone could not be changed. Try again."
    const val STOP = "Stop"
    const val REMOVE_TITLE = "Remove from list?"
    const val CANCEL_ONE_TITLE = "Cancel this link?"
    /** The service refuses every new open at once; a URL it handed out a moment ago works until its ten minutes end (sealed-bucket/spec/WEB_SHARING.md section 4). */
    const val CANCEL_ONE_BODY = "It stops working for anyone who opens it from now on. A page that is already open may keep working for a few minutes. This cannot be undone."

    fun siteSummary(site: SiteFacts?): String = when {
        site == null -> SITE_NONE
        site.serviceReady -> "${site.host}, with your share service"
        site.hasToken -> "${site.host}. Your share service is off: links work for at most 7 days and cannot be cancelled early"
        else -> "${site.host}. Links work for at most 7 days and cannot be cancelled early"
    }

    fun state(state: ShareState): String = when (state) {
        ShareState.LIVE -> "Live"
        ShareState.ENDED -> "Ended"
        ShareState.CANCELLED -> "Cancelled"
    }

    fun made(r: ShareRecord, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "Made " + ShareWords.moment(r.createdMs, nowMs, zone, locale)

    fun ends(r: ShareRecord, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String = when {
        r.endMs == 0L -> "No expiry"
        r.state(nowMs) == ShareState.ENDED -> "Ended " + ShareWords.moment(r.endMs, nowMs, zone, locale)
        else -> "Ends " + ShareWords.moment(r.endMs, nowMs, zone, locale)
    }

    /** One line for TalkBack and the row: its kinds of items, its state, when it was made and when it ends. */
    fun row(r: ShareRecord, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "${ShareWords.kinds(r.photos, r.videos)}. ${state(r.state(nowMs))}. ${made(r, nowMs, zone, locale)}. ${ends(r, nowMs, zone, locale)}."

    /** What a row's button adds to its label for TalkBack: the link it acts on. */
    fun buttonOf(r: ShareRecord, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "${ShareWords.kinds(r.photos, r.videos)}, ${made(r, nowMs, zone, locale).replaceFirstChar { it.lowercase() }}"

    /** Cancel link is offered for a live tier 2 link registered with the share service of the site saved now, which the owner allowed. */
    fun canCancel(r: ShareRecord, site: SiteFacts?, nowMs: Long): Boolean =
        r.tier == ShareTier.SERVICE && r.state(nowMs) == ShareState.LIVE && site?.serviceReady == true && r.serviceHost == site.host

    /** Why a live link shows no Cancel link, or null. */
    fun cannotCancel(r: ShareRecord, site: SiteFacts?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? = when {
        r.state(nowMs) != ShareState.LIVE || canCancel(r, site, nowMs) -> null
        r.tier == ShareTier.PRESIGNED -> "Cannot be cancelled early, ends on " + ShareWords.moment(r.endMs, nowMs, zone, locale)
        site == null || r.serviceHost != site.host -> "Made through a share service that is not set up now, so it cannot be cancelled from here."
        else -> "Turn on your share service to cancel it."
    }

    /** Remove from list asks first; a link that still works says it keeps working (tier 1 until its end; tier 2 until it ends or is cancelled elsewhere). */
    fun removeQuestion(r: ShareRecord, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String = when {
        r.state(nowMs) != ShareState.LIVE -> "Remove this link from the list?"
        r.tier == ShareTier.PRESIGNED -> "The link keeps working until ${ShareWords.moment(r.endMs, nowMs, zone, locale)}. Remove it from the list?"
        r.endMs == 0L -> "The link keeps working until it is cancelled, and once it is off this list only Cancel all links can end it. Remove it from the list?"
        else -> "The link keeps working until ${ShareWords.moment(r.endMs, nowMs, zone, locale)}, and once it is off this list only Cancel all links can end it sooner. Remove it from the list?"
    }

    /** Cancel all links asks first, with how many of this list's links through the service still work; the service ends every link it made before now. */
    fun cancelAllQuestion(live: Int): String {
        val count = when (live) {
            0 -> "None of the links on this list through your share service still work."
            1 -> "1 link on this list through your share service still works."
            else -> "$live links on this list through your share service still work."
        }
        return "$count Every link your share service made before now stops working for anyone who opens it from now on, also those made on another phone or no longer listed; " +
            "a page that is already open may keep working for a few minutes. Links made without the service keep working until they end."
    }

    const val CANCEL_ALL_TITLE = "Cancel all links?"

    /** What the service said when a cancel did not go through. */
    fun cancelFailed(why: ServiceWhy): String = "Not cancelled: your share service ${serviceSays(why)}. Try again."

    private fun serviceSays(why: ServiceWhy): String = when (why) {
        ServiceWhy.NOT_ALLOWED -> "is turned off"
        ServiceWhy.NO_TOKEN -> "has no owner token on this phone"
        ServiceWhy.UNREACHABLE -> "could not be reached"
        ServiceWhy.NOT_A_SERVICE -> "address did not answer as a share service"
        ServiceWhy.TOKEN_REFUSED -> "refused the owner token"
        ServiceWhy.ID_EXISTS, ServiceWhy.INVALID -> "did not accept the request"
        ServiceWhy.SERVICE_ERROR -> "had a problem"
        ServiceWhy.STOPPED -> "was stopped"
        ServiceWhy.RETRY -> "asked to try again in a moment"
    }

    // ------------------------------------------------------------------------------------------------------------- the share site

    const val SITE_TITLE = "Share site"
    const val SITE_INTRO = "A link opens on a site of your own, the viewer you deployed. Links made with only its address work for at most 7 days and cannot be cancelled early. " +
        "With the owner token of your share service, links can last longer, or never end, and can be cancelled."
    const val ADDRESS = "Address of your share site"
    const val ADDRESS_HINT = "For example d1234abcd.cloudfront.net"
    const val ADDRESS_EMPTY = "Type the address of your share site."
    const val ADDRESS_BAD = "Use the site's own address: a name with a dot, such as d1234abcd.cloudfront.net, with no path, port or user name."
    const val TOKEN = "Owner token (optional)"
    const val TOKEN_HINT = "The 43 characters deploy.sh printed. Leave it empty to make links without the service."
    const val TOKEN_BAD = "An owner token is 43 letters, digits, - and _. Check what deploy.sh printed."
    const val TOKEN_KEPT = "A token is saved. Type a new one to replace it, or leave this empty to keep it."
    const val REMOVE_TOKEN = "Remove the owner token"
    const val TOKEN_REMOVED = "Owner token removed. New links work for at most 7 days and cannot be cancelled early."
    const val SAVE = "Save"
    const val SAVED = "Saved."
    const val SAVE_FAILED = "Could not save. Try again."
    const val TEST = "Test connection"
    const val TESTING = "Asking your share service"
    const val SHOW = "Show"
    const val HIDE = "Hide"
    const val ALLOW = "Allow"
    const val NOT_NOW = "Not now"
    const val SERVICE_ROW = "Connect to your share service"

    fun serviceRowSummary(allowed: Boolean): String =
        if (allowed) "Allowed, to register, test and cancel links. Turn it off to stop anything being sent." else "Off. Nothing is sent to it, and links work for at most 7 days."

    fun consentTitle(host: String): String = "Connect to $host?"

    /** The consent sheet names the exact host and says what is sent (section 7, in its words). */
    fun consentBody(host: String): String =
        "${AppInfo.NAME} will connect to $host, your share service, only to register, test and cancel links, with your owner token. " +
            "It sends the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo. " +
            "The service also learns when a link is opened, which of its items are fetched and the internet addresses of the people who open it. " +
            "Nothing is sent until you allow this, and turning it off stops the next request."

    /** What Test connection found. */
    fun tested(why: ServiceWhy?): String = when (why) {
        null -> "Connected. Your share service answered and took the owner token."
        ServiceWhy.NOT_ALLOWED -> "Connecting to your share service is off. Turn it on first."
        ServiceWhy.NO_TOKEN -> "Add the owner token first."
        ServiceWhy.UNREACHABLE -> "Your share service could not be reached. Check the address and the connection, and try again."
        ServiceWhy.NOT_A_SERVICE -> "This address answered, but not as your share service. Check the address."
        ServiceWhy.TOKEN_REFUSED -> "Your share service refused the owner token. Check it."
        ServiceWhy.ID_EXISTS, ServiceWhy.INVALID, ServiceWhy.SERVICE_ERROR -> "Your share service had a problem. Try again later."
        ServiceWhy.STOPPED -> "Stopped."
        ServiceWhy.RETRY -> "Your share service asked to try again in a moment."
    }

    // ------------------------------------------------------------------------------------------------------------- Stop using

    /**
     * What Stop using says first about the links this phone made (section 7): how many still work, that it does not end them, and that the links made
     * with the share service can no longer be cancelled one by one from this phone; Cancel all still ends them once the share site is set up again.
     */
    fun stopUsingLine(live: Int?): String = when (live) {
        null -> "The list of links you made cannot be read, so how many still work is not known. Stop using does not end them. $AFTER_STOP "
        0 -> ""
        1 -> "1 link you made still works. Stop using does not end it. $AFTER_STOP "
        else -> "$live links you made still work. Stop using does not end them. $AFTER_STOP "
    }

    const val AFTER_STOP = "After Stop using, this phone can no longer cancel links made with your share service one by one; Cancel all links still ends them " +
        "once your share site is set up again. Until then they work until they end."
}

package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.sealedbucket.backup.cloud.CloudCode

/**
 * Who may see the recovery code on Back up photos, and when the check of a typed copy is offered. Pure, so the rules are tested; the screen only asks.
 * The code is shown only after the system's screen-lock confirmation answered OK for the very ask that began it, and never on a phone with no screen lock.
 */
internal object CodeAccess {
    enum class Ask { SHOW, CHECK }

    sealed interface Next {
        /** Ask the system to confirm the screen lock first. */
        data object ConfirmLock : Next

        /** No screen lock to confirm: the code stays hidden ([CloudText.NEEDS_LOCK]). */
        data object NeedsLock : Next

        /** Go straight on to typing a copy: it shows nothing, and typing the code proves the user holds it. */
        data object Type : Next
    }

    fun onAsk(ask: Ask, deviceSecure: Boolean): Next = when {
        deviceSecure -> Next.ConfirmLock
        ask == Ask.SHOW -> Next.NeedsLock
        else -> Next.Type
    }

    /** What to open after the lock confirmation ended: [asked] is the ask that launched it (null: none did, so a stray result opens nothing). */
    fun onLockResult(asked: Ask?, confirmed: Boolean): Ask? = if (confirmed) asked else null

    /**
     * Whether Back up photos shows the reminder to check the recovery code: a bucket is the destination, its key (and so the code to compare with) is on this phone, and the
     * check was not done yet. [keyRead] and [configRead] are false until the page has read them, so the card never flashes for a user who did the check.
     */
    fun reminderShown(isCloud: Boolean, keyRead: Boolean?, configRead: Boolean, config: CloudConfig): Boolean =
        isCloud && keyRead == true && configRead && !config.codeConfirmed

    /** A typed copy is worth checking once it can be the last four characters or the whole code (32 characters, dashes and spaces not counted). */
    fun canCheck(typed: String): Boolean = CloudCode.normalize(typed).length.let { it == LAST_FOUR || it == WHOLE }

    private const val LAST_FOUR = 4
    private const val WHOLE = 32
}

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteRules
import com.markfoundry.gallery.backup.cloud.removal.DeleteAsked
import com.markfoundry.gallery.backup.cloud.removal.DeleteCancelled
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.backup.cloud.removal.DeleteResult
import com.markfoundry.gallery.backup.cloud.removal.DeleteWait
import com.markfoundry.gallery.backup.cloud.removal.DeletesState
import com.markfoundry.gallery.backup.cloud.removal.HeldItem
import com.markfoundry.gallery.backup.cloud.removal.HeldKind
import com.markfoundry.gallery.backup.cloud.removal.HeldList
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.BannerTone
import java.util.Locale

/**
 * Every word of "Delete from cloud" (sealed-bucket/spec/CLOUD_DELETE.md section 13.1, with "cloud" for the storage): the confirm sheet, the card of
 * what waits and what was done, and the list of deleted items. Pure, so the wording is tested: each sentence promises something about what is
 * erased, when, and what stays. Counts and sizes only: never a name, a folder or an object id.
 */
object DeleteText {
    const val ACTION = "Delete from cloud"
    const val HELD_TITLE = "Deleted from cloud"
    const val CANCEL = "Cancel"
    const val CLOSE = "Close"
    const val MORE_DETAILS = "More details"
    const val SHOW = "Show"
    const val OK = "OK"
    const val PUT_BACK = "Put back"
    const val SHOW_ALL = "Show all"
    const val ERASE_NOW = "Erase now"
    const val CONFIRM = "Confirm"
    const val BACK_UP_AGAIN = "Back up again"
    const val LOADING = "Reading what was deleted"

    /** Why the bin is off, said in its label. */
    const val OFF_LIST = "Off until the list of this visit is complete and checked against your cloud."
    const val OFF_PHONE = "Off until this phone has been looked at."

    private fun n(count: Int, locale: Locale) = SizeFormat.count(count, locale)
    private fun items(count: Int, locale: Locale) = SizeFormat.items(count, locale)
    private fun they(count: Int) = if (count == 1) "It" else "They"
    private fun are(count: Int) = if (count == 1) "is" else "are"

    // ------------------------------------------------------------------------------------------------------------------- the confirm sheet

    fun title(count: Int, locale: Locale = Locale.getDefault()): String = "Delete ${items(count, locale)} from the cloud?"
    const val NOTHING_CHOSEN = "Nothing is chosen."
    fun size(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String = "${items(count, locale)}, ${SizeFormat.bytes(bytes, locale)}."
    fun leaves(count: Int): String = "${they(count)} ${if (count == 1) "leaves" else "leave"} your cloud library on every device."

    /** What stays: the copies on this phone. Said only for the items that have one. */
    fun phoneCopies(count: Int, onPhone: Int, locale: Locale = Locale.getDefault()): String? = when {
        onPhone <= 0 -> null
        count == 1 -> "It is on this phone too. That copy stays."
        onPhone >= count -> "They are all on this phone too. Those copies stay."
        onPhone == 1 -> "1 is on this phone too. That copy stays."
        else -> "${n(onPhone, locale)} are on this phone too. Those copies stay."
    }

    fun held(count: Int, days: Int): String =
        "${they(count)} ${are(count)} kept in \"$HELD_TITLE\" for $days days. Until then you can put ${if (count == 1) "it" else "them"} back."

    /**
     * What is permanent, and how much room it gives back: no day is promised (an item is erased a day or more after its hold ends, by a run on
     * Wi-Fi). [cannotErase]: an earlier run found that the key in use can only hide, so nothing is said to be erased or freed.
     */
    fun after(count: Int, bytes: Long, days: Int, locale: Locale = Locale.getDefault(), cannotErase: Boolean = false): String =
        if (cannotErase) {
            "After $days days ${they(count).lowercase()} ${if (count == 1) "stays" else "stay"} hidden and still stored in your cloud. The key this app uses cannot erase files, so no space is freed."
        } else {
            "After $days days or more ${they(count).lowercase()} ${are(count)} erased from your cloud and ${SizeFormat.bytes(bytes, locale)} is freed. That is permanent."
        }

    /** The warning: the items with no copy on this phone are gone for good once the hold is over. */
    fun notOnPhone(count: Int, notOnPhone: Int, days: Int, locale: Locale = Locale.getDefault()): String? = when {
        notOnPhone <= 0 -> null
        count == 1 -> "It is not on this phone. After $days days it cannot be got back."
        notOnPhone >= count -> "None of them is on this phone. After $days days they cannot be got back."
        notOnPhone == 1 -> "1 of them is not on this phone. After $days days it cannot be got back."
        else -> "${n(notOnPhone, locale)} of them are not on this phone. After $days days they cannot be got back."
    }

    fun largePart(count: Int, librarySize: Int, locale: Locale = Locale.getDefault()): String = "This is a large part of your backup (${n(count, locale)} of ${n(librarySize, locale)})."
    /** No updated build is promised: the other readers of format 2 (the iPhone app, the web viewer) are not released yet. */
    const val FIRST_DELETE = "After this, older versions of the app and other apps that use this cloud cannot open this backup until they are updated. An update may not be out yet."
    const val NOT_BACKED_UP_AGAIN = "A photo you delete from the cloud is not backed up again by itself. If you move or edit it on this phone, it is backed up as a new item."
    const val NOTHING_YET = "Nothing is erased when you tap Delete. The request is saved on this phone and sent on Wi-Fi, after any backup or restore has finished."
    const val SOONER = "To erase sooner, open \"$HELD_TITLE\" and choose Erase now. That takes a day or more."
    const val LINKS = "People who have a share link to these items can open them until they are erased."

    /** The number as plain digits, as it must be typed (no grouping: "1200", not "1,200"). */
    fun typeLabel(count: Int): String = "Type $count to confirm"
    fun deleteButton(count: Int, locale: Locale = Locale.getDefault()): String = "Delete ${n(count, locale)} from cloud"

    /** Some of what was chosen is named by an earlier request that waits: the whole request was refused, and a second try changes nothing. */
    fun alreadyWait(count: Int, locale: Locale = Locale.getDefault()): String =
        "${n(count, locale)} of these already ${if (count == 1) "waits" else "wait"} for an earlier request. Nothing was changed."

    /** Why a tap on the red button saved nothing. "Try again" is said only when a second try can work. */
    fun refused(asked: DeleteAsked.Refused, locale: Locale = Locale.getDefault()): String = when {
        asked.alreadyAsked > 0 -> alreadyWait(asked.alreadyAsked, locale)
        else -> asked.why?.let { "${CloudLibraryText.refusedTitle(it)}. Nothing was deleted." } ?: "That could not be done now. Nothing was deleted. Try again in a moment."
    }

    // ---------------------------------------------------------------------------------------------------------------------------- the card

    private fun whenReached(wait: DeleteWait, state: DeletesState): String = when (wait) {
        DeleteWait.NETWORK -> "when your cloud can be reached on Wi-Fi."
        DeleteWait.BUSY -> "when the backup or restore has finished."
        DeleteWait.TIME -> "later. Waiting for your cloud to give its time."
        DeleteWait.CONFIRM -> "later. Waiting for your cloud to confirm a change."
        DeleteWait.CANNOT -> "when your cloud can be used again." + (state.refused?.let { " ${CloudLibraryText.refusedTitle(it)}." } ?: "")
    }

    /**
     * What waits. Only what no run has started on is said to be saved here and still to be sent; what a run started on
     * ([DeletesState.begunDeletes]) may be applied in the cloud already, and is said so.
     */
    fun waiting(state: DeletesState, locale: Locale = Locale.getDefault()): String? {
        if (state.waiting == 0) return null
        val end = whenReached(state.wait, state)
        val begun = state.begunDeletes.coerceIn(0, state.waitingDeletes)
        val unsent = state.waitingDeletes - begun
        return buildList {
            // A delete and an "Erase now" wait in one count, and an item asked to be erased now is deleted already: said as what was asked.
            if (unsent > 0) add("A request to delete or erase ${items(unsent, locale)} is saved on this phone. It is sent $end")
            if (begun > 0) add("A request to delete or erase ${items(begun, locale)} was started and may be applied in your cloud already. It is finished $end")
            if (state.waitingPutBacks > 0) add("${items(state.waitingPutBacks, locale)} will be put back in the cloud $end")
        }.joinToString(" ")
    }

    /**
     * What the last run did, one sentence per thing that happened. "Erased" is said only of what is gone. [cannotErase]: this run, or an earlier
     * one, found that the key in use can only hide: then nothing is promised to be erased or freed.
     */
    fun result(r: DeleteResult, locale: Locale = Locale.getDefault(), cannotErase: Boolean = false): List<String> = buildList {
        val hides = cannotErase || r.cannotErase
        if (r.held > 0) {
            val then = when {
                hides -> "${they(r.held)} ${if (r.held == 1) "stays" else "stay"} hidden and still stored after that."
                else -> r.heldBytes?.let { "After that ${SizeFormat.bytes(it, locale)} is freed in your cloud." } ?: "After that ${they(r.held).lowercase()} ${are(r.held)} erased."
            }
            add("Deleted ${items(r.held, locale)} from the cloud. ${they(r.held)} ${if (r.held == 1) "stays" else "stay"} held for ${r.holdDays} days or more. $then")
        }
        if (r.erasing > 0) {
            add(if (hides) "${items(r.erasing, locale)} ${if (r.erasing == 1) "stays" else "stay"} hidden in your cloud and ${are(r.erasing)} not erased." else "${items(r.erasing, locale)} will be erased from your cloud. That takes a day or more.")
        }
        if (r.erased > 0) add("Erased ${items(r.erased, locale)} from your cloud." + (r.erasedBytes?.let { " ${SizeFormat.bytes(it, locale)} is freed." } ?: ""))
        if (r.putBack > 0) add("Put ${items(r.putBack, locale)} back in the cloud.")
        if (r.putBackElsewhere > 0) add("${items(r.putBackElsewhere, locale)} ${wasWere(r.putBackElsewhere)} put back on another device and ${wasWere(r.putBackElsewhere)} not erased.")
        if (r.erasedElsewhere > 0) add("${items(r.erasedElsewhere, locale)} ${wasWere(r.erasedElsewhere)} erased on another device and ${wasWere(r.erasedElsewhere)} not put back.")
        if (r.erasedBefore > 0) add("${items(r.erasedBefore, locale)} ${wasWere(r.erasedBefore)} erased before ${if (r.erasedBefore == 1) "it" else "they"} could be put back.")
        if (r.tooLate > 0) add("${items(r.tooLate, locale)} could no longer be put back.")
        if (r.cannotErase || (hides && r.held + r.erasing > 0)) add(CANNOT_ERASE)
        if (r.erasePaused) add(ERASE_PAUSED)
    }

    private fun wasWere(count: Int) = if (count == 1) "was" else "were"

    const val CANNOT_ERASE = "This key cannot erase files. The items are hidden in your cloud but still stored. Use a key that can delete files."
    const val ERASE_PAUSED = "Erasing is paused: part of your cloud's list cannot be read."

    // -------------------------------------------------------------------------------------------------------------- the list of deleted items

    fun heldMenu(count: Int?, locale: Locale = Locale.getDefault()): String = if (count == null || count == 0) HELD_TITLE else "$HELD_TITLE (${n(count, locale)})"
    /** No day is promised: an item is erased a day or more after its hold ends, and with a key that can only hide ([cannotErase]) never. */
    fun heldTop(days: Int, cannotErase: Boolean = false): String =
        if (cannotErase) "Items here are hidden on every device. They stay stored in your cloud." else "Items here are erased from your cloud after $days days or more."
    const val HELD_EMPTY = "Nothing is waiting to be erased."
    const val HELD_UNKNOWN = "The list of your cloud has not been read in full yet, so deleted items are not shown. Open the Cloud library on Wi-Fi, wait for it to finish, and try again."

    /** Why nothing here is being erased now, as far as this phone knows: said in place of "Being erased". */
    enum class NotErasing(val words: String) {
        /** The key in use can only hide. */
        KEY("This key cannot erase files."),

        /** The last run paused erasing: part of the list cannot be read. */
        LIST("Part of your cloud's list cannot be read."),

        /** The last run was refused by the cloud. */
        CLOUD("Your cloud cannot be used now."),
    }

    /** [NotErasing] from what the list read ([cannotErase]) and what the last run said ([state]); null: nothing known stops the next run from erasing. */
    fun notErasing(cannotErase: Boolean, state: DeletesState?): NotErasing? = when {
        cannotErase || state?.result?.cannotErase == true -> NotErasing.KEY
        state?.result?.erasePaused == true -> NotErasing.LIST
        state?.wait == DeleteWait.CANNOT -> NotErasing.CLOUD
        else -> null
    }

    /**
     * Where one item is, in a sentence. "Being erased" is said only while nothing known stops a run from erasing ([stopped] null): otherwise the
     * item is hidden and waiting, with the reason. An item in its hold is said to be kept, and "then erased" only with a key that can erase.
     */
    fun kind(item: HeldItem, nowMs: Long, stopped: NotErasing? = null): String = when {
        item.asked -> "A request for this item is waiting."
        item.kind == HeldKind.HELD -> CloudDeleteRules.daysLeft(item.purgeAfterMs, nowMs).let { d ->
            "Kept for about ${if (d == 1) "1 more day" else "$d more days"}" + if (stopped == NotErasing.KEY) ". ${NotErasing.KEY.words}" else ", then erased"
        }
        item.kind == HeldKind.KEPT ->
            if (stopped == NotErasing.KEY) "Kept. ${NotErasing.KEY.words} Put it back to restore it." else "Kept for now, and may be erased after about a day. Put it back to keep it."
        item.kind == HeldKind.ERASED_ON_PHONE -> if (item.againAsked) "Erased from the cloud. Backed up again at the next backup." else "Erased from the cloud. Still on this phone."
        else -> listOfNotNull(
            if (stopped == null) "Being erased" else "Hidden, waiting. ${stopped.words.removeSuffix(".")}",
            "It can still be put back".takeIf { item.kind == HeldKind.BEING_ERASED },
            "Backed up again at the next backup".takeIf { item.kind != HeldKind.BEING_ERASED && item.againAsked },
        ).let { parts -> if (parts.size == 1 && stopped == null) parts[0] else parts.joinToString(". ") + "." }
    }

    /** The size, when this phone knows it, and whether a file of it is known to be here. Nothing is said of a phone copy that is not known. */
    fun facts(item: HeldItem, locale: Locale = Locale.getDefault()): String? =
        listOfNotNull(item.sizeBytes?.let { SizeFormat.bytes(it, locale) }, "on this phone".takeIf { item.onPhone && item.kind != HeldKind.ERASED_ON_PHONE })
            .joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { null }

    /** What TalkBack reads for a row: what it is, its facts, where it is. */
    fun rowLabel(item: HeldItem, nowMs: Long, stopped: NotErasing? = null, locale: Locale = Locale.getDefault()): String =
        listOfNotNull(when (item.isVideo) { true -> "Video"; false -> "Photo"; null -> "Item" }, facts(item, locale), kind(item, nowMs, stopped)).joinToString(", ")

    fun eraseTitle(count: Int, cannotErase: Boolean, locale: Locale = Locale.getDefault()): String =
        if (cannotErase) "Hide ${items(count, locale)} in your cloud?" else "Erase ${items(count, locale)} from your cloud?"

    fun eraseBody(count: Int, cannotErase: Boolean): String =
        if (cannotErase) "${they(count)} will still be stored. This key cannot erase files." else "This cannot be undone. Erasing takes a day or more."

    /** For how many of them this phone knows of no copy. It says what was found, not that there is none. */
    fun eraseNoCopy(count: Int, noCopy: Int, locale: Locale = Locale.getDefault()): String? = when {
        noCopy <= 0 -> null
        count == 1 -> "No copy of it was found on this phone."
        noCopy >= count -> "No copy of them was found on this phone."
        else -> "For ${n(noCopy, locale)} of them no copy was found on this phone."
    }

    fun eraseButton(count: Int, cannotErase: Boolean, locale: Locale = Locale.getDefault()): String = "${if (cannotErase) "Hide" else "Erase"} ${n(count, locale)}"

    /** What a tap in the list was answered with. */
    fun askedPutBack(count: Int, locale: Locale = Locale.getDefault()): String = "Saved. ${items(count, locale)} will be put back when your cloud can be reached on Wi-Fi."
    fun askedErase(count: Int, locale: Locale = Locale.getDefault()): String = "Saved. ${items(count, locale)} will be erased. That takes a day or more."
    const val ASKED_AGAIN = "It is backed up again at the next backup."
    const val NOT_ASKED = "That could not be done now. Nothing was changed. Try again in a moment."

    /** What a put back or an erase in the list was answered with: [ok] when it was saved, else why not. */
    fun asked(answer: DeleteAsked, ok: String, locale: Locale = Locale.getDefault()): String = when {
        answer is DeleteAsked.Saved -> ok
        answer is DeleteAsked.Refused && answer.alreadyAsked > 0 -> alreadyWait(answer.alreadyAsked, locale)
        else -> NOT_ASKED
    }

    /** The saved requests could not be opened for a Cancel: nothing changed, and a second try can work. */
    const val NOT_CANCELLED = "Could not cancel now. Nothing was changed. Try again in a moment."

    /** Said on the card while a delete and a put back both wait: its Cancel never drops a put back (dropped, the item would be erased when its hold ends). */
    const val CANCEL_KEEPS_PUT_BACKS = "Cancel takes back the delete only. A put back is not cancelled."

    /**
     * A run had already started on these when Cancel was tapped ([deletes] to be held, [erases] to be erased within a day). A second try can
     * never take them back, so nothing here invites one. A delete can be put back once it is applied; nothing is promised of an erase.
     */
    fun alreadyStarted(deletes: Int, erases: Int): String? {
        val count = deletes + erases
        if (count <= 0) return null
        val said = "${they(count)} already started, so ${they(count).lowercase()} cannot be taken back."
        return when {
            deletes <= 0 -> said
            erases <= 0 -> "$said You can put ${if (count == 1) "it" else "them"} back after."
            else -> "$said What was deleted can be put back after."
        }
    }

    /** What a Cancel on the card is answered with, when there is something to say (null: the card itself shows what is left). */
    fun cancelSaid(answer: DeleteCancelled?): String? = if (answer == null) NOT_CANCELLED else alreadyStarted(answer.startedDeletes, answer.startedErases)
}

/**
 * What the confirm sheet says for the chosen [items] (the brief's order: how many and how much, what leaves, what stays, the hold, what is
 * permanent). [warnings] are read before the button. The sheet deletes from the cloud only: the copies on this phone are never touched.
 */
data class DeleteSheetPage(
    val title: String,
    val facts: List<String>,
    val warnings: List<String>,
    val details: List<String>,
    val count: Int,
    val notOnPhone: Int,
    val typeLabel: String,
    val button: String,
    /** False only for one item deleted from the viewer: Confirm with nothing typed. */
    val asksCount: Boolean = true,
) {
    /** The red button: something is chosen and, where it is asked, its count was typed. */
    fun mayConfirm(typed: String): Boolean = if (asksCount) CloudDeleteRules.mayConfirm(count, typed) else count == 1

    companion object {
        /** [cannotErase]: an earlier run found that the key in use can only hide ([CloudDeleteFacts.cannotErase]); the sheet then promises no erasure. */
        fun of(
            items: List<DeleteItem>,
            librarySize: Int,
            firstDelete: Boolean,
            cannotErase: Boolean = false,
            days: Int = CloudDeleteRules.HOLD_DAYS,
            locale: Locale = Locale.getDefault(),
            askCount: Boolean = true,
        ): DeleteSheetPage {
            val chosen = items.distinctBy { it.id }
            val count = chosen.size
            if (count == 0) return DeleteSheetPage(DeleteText.ACTION, listOf(DeleteText.NOTHING_CHOSEN), emptyList(), emptyList(), 0, 0, "", DeleteText.ACTION)
            val bytes = chosen.sumOf { it.sizeBytes }
            val onPhone = chosen.count { it.onPhone }
            val facts = listOfNotNull(
                DeleteText.size(count, bytes, locale),
                DeleteText.leaves(count),
                DeleteText.phoneCopies(count, onPhone, locale),
                DeleteText.held(count, days),
                DeleteText.after(count, bytes, days, locale, cannotErase),
            )
            val warnings = listOfNotNull(
                DeleteText.CANNOT_ERASE.takeIf { cannotErase },
                DeleteText.notOnPhone(count, count - onPhone, days, locale),
                DeleteText.largePart(count, librarySize, locale).takeIf { CloudDeleteRules.largePart(count, librarySize) },
                DeleteText.FIRST_DELETE.takeIf { firstDelete },
            )
            val details = listOf(DeleteText.NOTHING_YET, DeleteText.SOONER, DeleteText.NOT_BACKED_UP_AGAIN, DeleteText.LINKS)
            val asks = askCount || count != 1
            val button = if (asks) DeleteText.deleteButton(count, locale) else DeleteText.CONFIRM
            return DeleteSheetPage(DeleteText.title(count, locale), facts, warnings, details, count, count - onPhone, DeleteText.typeLabel(count), button, asks)
        }
    }
}

/** What the card says: what waits (with Cancel while a delete or an erase waits that no run has started on), else what the last run did (Show, OK). Null: no card. */
data class DeleteCardPage(val text: String, val tone: BannerTone, val canCancel: Boolean, val isResult: Boolean) {
    companion object {
        /** [cannotErase]: an earlier run found that the key in use can only hide ([CloudDeleteFacts.cannotErase]). */
        fun of(state: DeletesState, locale: Locale = Locale.getDefault(), cannotErase: Boolean = false): DeleteCardPage? {
            DeleteText.waiting(state, locale)?.let {
                // Cancel is offered only for what it can take back, and says what it leaves alone.
                val canCancel = state.cancellable > 0
                val text = if (canCancel && state.waitingPutBacks > 0) "$it ${DeleteText.CANCEL_KEEPS_PUT_BACKS}" else it
                return DeleteCardPage(text, if (state.wait == DeleteWait.CANNOT) BannerTone.WARNING else BannerTone.NEUTRAL, canCancel, isResult = false)
            }
            val r = state.result?.takeUnless { it.nothing } ?: return null
            val words = DeleteText.result(r, locale, cannotErase)
            val warn = DeleteText.CANNOT_ERASE in words || r.erasePaused || r.erasedBefore > 0 || r.tooLate > 0 || r.erasedElsewhere > 0
            return DeleteCardPage(words.joinToString(" "), if (warn) BannerTone.WARNING else BannerTone.NEUTRAL, canCancel = false, isResult = true)
        }
    }
}

/** One row of the list of deleted items: its words and the buttons it has. */
data class HeldRow(val item: HeldItem, val kind: String, val facts: String?, val label: String, val putBack: Boolean, val eraseNow: Boolean, val backUpAgain: Boolean)

/** What the list of deleted items shows. [message]: said in place of the rows (not read whole, or nothing there). */
data class HeldPage(val top: String, val message: String?, val banner: String?, val rows: List<HeldRow>) {
    companion object {
        /** [state]: what waits and what the last run said, for why nothing is being erased now ([DeleteText.notErasing]). */
        fun of(list: HeldList, nowMs: Long, state: DeletesState? = null, days: Int = CloudDeleteRules.HOLD_DAYS, locale: Locale = Locale.getDefault()): HeldPage {
            if (!list.known) return HeldPage(DeleteText.heldTop(days), DeleteText.HELD_UNKNOWN, null, emptyList())
            val stopped = DeleteText.notErasing(list.cannotErase, state)
            val rows = list.items.map {
                HeldRow(it, DeleteText.kind(it, nowMs, stopped), DeleteText.facts(it, locale), DeleteText.rowLabel(it, nowMs, stopped, locale), it.canPutBack, it.canEraseNow, it.canBackUpAgain)
            }
            return HeldPage(
                DeleteText.heldTop(days, list.cannotErase), DeleteText.HELD_EMPTY.takeIf { rows.isEmpty() }, DeleteText.CANNOT_ERASE.takeIf { list.cannotErase }, rows,
            )
        }
    }
}

/** The erase confirm for [items]: how many, what is permanent, how many have no copy here. One item is Confirm or Cancel; more are typed. */
data class ErasePage(val title: String, val lines: List<String>, val count: Int, val typeLabel: String, val button: String) {
    val asksCount: Boolean get() = count != 1

    fun mayConfirm(typed: String): Boolean = if (asksCount) CloudDeleteRules.mayConfirm(count, typed) else true

    companion object {
        fun of(items: List<HeldItem>, cannotErase: Boolean, locale: Locale = Locale.getDefault()): ErasePage {
            val count = items.size
            val lines = listOfNotNull(DeleteText.eraseBody(count, cannotErase), DeleteText.eraseNoCopy(count, items.count { !it.onPhone }, locale))
            return ErasePage(DeleteText.eraseTitle(count, cannotErase, locale), lines, count, DeleteText.typeLabel(count), if (count == 1) DeleteText.CONFIRM else DeleteText.eraseButton(count, cannotErase, locale))
        }
    }
}

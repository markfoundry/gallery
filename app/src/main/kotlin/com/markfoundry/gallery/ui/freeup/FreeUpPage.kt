package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.CheckMethod
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpOffer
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

/** Every button the Free up space screens can show. The label comes from [FreeUpText.actionLabel]; [tag] is its test tag. */
enum class FreeUpAction(val tag: String) {
    CHECK("freeup-check-start-btn"),
    STOP_CHECK("freeup-check-stop-btn"),
    GO_ON("freeup-go-on-btn"),
    MOVE("freeup-move-open-btn"),
    CONFIRM_MOVE("freeup-move-confirm-btn"),
    CANCEL_MOVE("freeup-move-cancel-btn"),
    STOP_MOVE("freeup-move-stop-btn"),
    PUT_BACK("freeup-put-back-btn"),
    PUT_BACK_GONE("freeup-put-back-gone-btn"),
    LOOK_AGAIN("freeup-look-again-btn"),
    PUT_BACK_UNLOOKED("freeup-put-back-unlooked-btn"),
    OPEN_TRASH("freeup-trash-open-btn"),
    BACK_UP_AGAIN("freeup-backup-again-btn"),
    SHOW_THEM("freeup-no-match-show-btn"),
    CHOOSE_AGAIN("freeup-choices-open-btn"),
    SEE_CHECKED("freeup-checked-open-btn"),
    DONE("freeup-done-btn"),
    FREED_UP("freeup-freed-open-btn"),
    BACK_UP_PHOTOS("freeup-backup-page-btn"),
    BACK_UP_NOW("freeup-backup-now-btn"),
    OPEN_VAULT("freeup-vault-open-btn"),
    TRY_AGAIN("freeup-try-again-btn"),
    SETTINGS_PAGE("freeup-settings-open-btn"),
    ALLOW_LOCATION("freeup-allow-location-btn"),
    ALLOW_MEDIA_MANAGEMENT("freeup-media-management-btn"),
    DRIVES("freeup-drives-open-btn"),
}

/** The step the screen is in. It is always worked out again from the engine's own numbers ([FreeUpPages.stepOf]). */
enum class FreeUpStep { LOADING, BLOCKED, CHOOSE, CHECKING, READY, MOVING, RESULT }

data class FolderChoice(val key: String, val name: String, val count: Int)

/** A move in this process: [moved] of [total] are in Trash so far. [stopping]: Stop was tapped, the move ends after its batch. */
data class MoveRun(val moved: Int = 0, val total: Int = 0, val stopping: Boolean = false)

/**
 * What the screens know now: the engine's last answers and the few things only the screen holds (the choices, an open confirm, the
 * result of a move seen in this session). Nothing here is believed over the engine: [FreeUpController.refresh] reads it again.
 */
data class FreeUpUi(
    val loaded: Boolean = false,
    val options: FreeUpOptions = FreeUpOptions(),
    val folders: List<FolderChoice> = emptyList(),
    val driveName: String = "",
    /** The destination is a bucket (sealed-bucket/spec/CLOUD_DELETE.md 13.2): the same steps, with the bucket's words. */
    val bucket: Boolean = false,
    val refusal: FreeUpRefusal? = null,
    val couldNotRead: Boolean = false,
    val offer: FreeUpOffer? = null,
    val summary: FreeUpSummary = FreeUpSummary(destination = null),
    val check: FreeUpCheckState = FreeUpCheckState(),
    val starting: Boolean = false,
    val manage: ManageStatus = ManageStatus.UNSUPPORTED,
    val move: MoveRun? = null,
    val result: MoveResult? = null,
    val choosing: Boolean = false,
    val confirming: Boolean = false,
    val busy: Boolean = false,
    val locationAsked: Boolean = false,
    val checkedWith: FreeUpOptions? = null,
    val notice: String? = null,
    /** What the last "Put them back" said, while it is still true (see [PutBackNote]). */
    val putBack: PutBackNote? = null,
    /**
     * The move threw: its result carries no counts and stays until Done. The page says it stopped and where to look, and "Waiting for
     * Android" only while a read after the move ([resultInTrash] is 0 or more) shows photos waiting.
     */
    val moveFailed: Boolean = false,
    /** What the journal held in Trash when the result was first read after the move (-1: not read yet): a later difference means the figure under the headline is no longer the move's. */
    val resultInTrash: Int = -1,
    val nowMs: Long = 0,
    /** The result a tap on Move, Go on or Try again put aside while the confirm is up: Cancel brings it back (see [FreeUpController.cancelMove]). */
    val held: HeldResult? = null,
)

/**
 * A result put aside for the confirm, with what goes with it, exactly as it was: the page is the Ready page while the confirm is up, and the result's own once it is cancelled.
 * [result] is null for a put back's note alone (a put back that ended the result): the note comes back on the Ready page.
 */
data class HeldResult(val result: MoveResult?, val moveFailed: Boolean, val putBack: PutBackNote?, val resultInTrash: Int)

/**
 * What "Put them back" said. [batch] ties it to the result it was said about (empty: the put back ended the result, and the words stay
 * until they are let go): it is dropped with that result, or when the journal's count in Trash is no longer [inTrashAt] (the items were
 * deleted or restored since, so "50 are still in Trash" would be a claim about the past). [movingAt] is the journal's count of photos
 * still being settled when it was said, and only when the words say so (-1: they do not): when that count is no longer the journal's,
 * the note is dropped, since an Allow that landed since makes "still being settled" a statement about the past. [left] is the
 * engine's count of the move's own items still in Trash, [gone] of those no longer in Trash as Free up space left them, [back] how
 * many this tap put back (-1 when it sent a request): a tap that gives the same three counts again with no request sent by either
 * tap changes nothing. [waits]: there is
 * nothing for another tap to do until the journal changes, so the button looks it (and the note going with [movingAt] gives it back).
 */
data class PutBackNote(
    val text: String,
    val batch: String,
    val left: Int,
    val gone: Int,
    val inTrashAt: Int = -1,
    val back: Int = -1,
    val movingAt: Int = -1,
    val waits: Boolean = false,
    /**
     * The result's count of photos that changed after their check, when this put back ended the result: the warning under its headline went
     * with it, so the note says it again, in the warning tone (0: nothing to say).
     */
    val changed: Int = 0,
)

enum class NoteTone { INFO, NEUTRAL, WARNING }

data class PageAction(val action: FreeUpAction, val label: String, val enabled: Boolean = true)

/** One thing on a page, top to bottom. The composables draw them; the tests read them. */
sealed interface FreeUpBlock {
    /** The big number and the line under it. */
    data class Headline(val big: String, val sub: String?, val live: Boolean = false) : FreeUpBlock

    /** [detail]: one of the longer words of a step, drawn together behind one "How it works" row at the foot of the page. */
    data class Text(val text: String, val quiet: Boolean = false, val detail: Boolean = false) : FreeUpBlock

    data class Note(val text: String, val tone: NoteTone, val actions: List<PageAction> = emptyList()) : FreeUpBlock

    /** The age, kinds, folders and the two switches, drawn from [FreeUpUi.options]. */
    data object Choices : FreeUpBlock

    data class Stays(val rows: List<String>) : FreeUpBlock

    /** What a bucket's check kept: [title] ("42 kept") and a row a reason, each a button with its count that opens the list of those. */
    data class Kept(val title: String, val rows: List<KeptRow>) : FreeUpBlock

    /** [fraction] null: not known yet. */
    data class Progress(val fraction: Float?, val line: String, val sub: String?) : FreeUpBlock

    /** [primaryLast]: the filled button is drawn under the others (Done on a result, so one tap on it is not the first thing in reach of Put them back). */
    data class Buttons(val primary: PageAction?, val secondary: List<PageAction> = emptyList(), val primaryLast: Boolean = false) : FreeUpBlock
}

/** One reason of [FreeUpBlock.Kept]: its words with the count ([label]); [tag] is the row's test tag. */
data class KeptRow(val why: FreeUpWhy, val count: Int, val label: String) {
    val tag: String get() = "freeup-kept-" + why.name.lowercase(Locale.ROOT).replace('_', '-') + "-btn"
}

/** The confirm before anything moves: two buttons, no ticks. */
data class FreeUpConfirm(val title: String, val text: String, val confirm: PageAction, val cancel: PageAction)

data class FreeUpPage(val step: FreeUpStep, val blocks: List<FreeUpBlock>, val confirm: FreeUpConfirm? = null)

/** From the engine's numbers to the page (design 2.3, 2.4), pure so every state and every refusal is a test. */
object FreeUpPages {
    /** Which step. The engine's journal is the truth: a result seen in this session only decides between two pages that are both true. */
    fun stepOf(ui: FreeUpUi): FreeUpStep = when {
        !ui.loaded -> FreeUpStep.LOADING
        ui.move != null -> FreeUpStep.MOVING
        ui.check.active || ui.starting -> FreeUpStep.CHECKING
        ui.result != null && !ui.choosing -> FreeUpStep.RESULT
        ui.refusal != null || ui.couldNotRead -> FreeUpStep.BLOCKED
        !ui.choosing && (ui.summary.verified > 0 || ui.summary.noMatch.isNotEmpty()) -> FreeUpStep.READY
        else -> FreeUpStep.CHOOSE
    }

    fun of(ui: FreeUpUi, locale: Locale = Locale.getDefault(), zone: ZoneId = ZoneId.systemDefault()): FreeUpPage {
        val step = stepOf(ui)
        return when (step) {
            FreeUpStep.LOADING -> FreeUpPage(step, emptyList())
            FreeUpStep.BLOCKED -> FreeUpPage(step, blocked(ui, locale, zone))
            FreeUpStep.CHOOSE -> FreeUpPage(step, choose(ui, locale, zone))
            FreeUpStep.CHECKING -> FreeUpPage(step, checking(ui, locale))
            FreeUpStep.READY -> ready(ui, locale, zone)
            FreeUpStep.MOVING -> FreeUpPage(step, moving(ui, locale))
            FreeUpStep.RESULT -> FreeUpPage(step, result(ui, ui.result!!, locale, zone))
        }
    }

    private fun act(a: FreeUpAction, count: Int = 0, locale: Locale = Locale.getDefault(), enabled: Boolean = true) =
        PageAction(a, FreeUpText.actionLabel(a, count, locale), enabled)

    /** What is in Trash and what was freed, at the top of the pages that are not busy: the state the engine's journal holds. */
    private fun standing(ui: FreeUpUi, locale: Locale, zone: ZoneId): List<FreeUpBlock> = buildList {
        val s = ui.summary
        addAll(gone(ui, locale, ofResult = false))
        // Photos Free up space may have moved to Trash after they changed: as loud, with the way to Trash unless a note below has it.
        if (s.changedThenTrashed > 0) {
            val trash = if (s.inTrash == 0 && s.moving == 0) listOf(act(FreeUpAction.OPEN_TRASH, locale = locale)) else emptyList()
            add(FreeUpBlock.Note(FreeUpTrashText.changedThenTrashed(s.changedThenTrashed, s.changedThenTrashedEndsSec, ui.nowMs, locale, zone), NoteTone.WARNING, trash))
        }
        // The way to Trash is this note's button unless the Trash note below has it (photos in Trash too).
        if (s.moving > 0) add(FreeUpBlock.Note(FreeUpText.stillMoving(s.moving, locale), NoteTone.WARNING, if (s.inTrash == 0) listOf(act(FreeUpAction.OPEN_TRASH, locale = locale)) else emptyList()))
        if (s.inTrash > 0) {
            // Right after a put back its own note says what Restore does: the way to delete is not said beside it.
            // Nor while some in Trash have no copy left in the bucket, or no look at it since their move (whatever the backup goes to now),
            // or may have been moved there after they changed.
            val howToDelete = ui.putBack == null && s.copyGone == 0 && s.notLookedAfter == 0 && s.changedThenTrashed == 0
            add(FreeUpBlock.Note(FreeUpText.inTrash(s.inTrashBytes, s.trashEndsSec, zone, locale, howToDelete = howToDelete), NoteTone.INFO, listOf(act(FreeUpAction.OPEN_TRASH, locale = locale))))
        }
        if (s.freed > 0) {
            add(FreeUpBlock.Note(FreeUpText.freedLine(s.freed, s.freedBytes, locale), NoteTone.NEUTRAL, listOf(act(FreeUpAction.FREED_UP, locale = locale))))
        }
        addAll(notices(ui, locale, trashAction = s.inTrash == 0 && s.moving == 0 && s.changedThenTrashed == 0))
    }

    /**
     * What a put back said, then any other notice. When some of the items are no longer in Trash as Free up space left them the way to
     * Trash is offered with it, unless the page has one already ([trashAction] false).
     */
    private fun notices(ui: FreeUpUi, locale: Locale, trashAction: Boolean): List<FreeUpBlock> = buildList {
        ui.putBack?.let { n ->
            add(FreeUpBlock.Note(n.text, if (n.changed > 0) NoteTone.WARNING else NoteTone.INFO, if (n.gone > 0 && trashAction) listOf(act(FreeUpAction.OPEN_TRASH, locale = locale)) else emptyList()))
        }
        ui.notice?.let { add(FreeUpBlock.Note(it, NoteTone.INFO)) }
    }

    /**
     * Photos in Trash whose copy was gone from the bucket after their move (an erase on another device in between): said first on every
     * page that is not busy, with the one button that takes exactly those out of Trash again, until they are.
     */
    /** [ofResult]: under a move's result, whose photos "these" are; any other page has no list, so it says "photos in Trash". */
    private fun gone(ui: FreeUpUi, locale: Locale, ofResult: Boolean): List<FreeUpBlock> = buildList {
        // Whatever the backup goes to now (none, another bucket, a drive): a bucket's journal said it, and Put them back needs no copy.
        val n = ui.summary.copyGone
        if (n > 0) {
            val elsewhere = ui.summary.goneElsewhere > 0
            add(FreeUpBlock.Note(if (ofResult) BucketText.goneAfterMove(n, locale, elsewhere) else BucketText.goneInTrash(n, locale, elsewhere), NoteTone.WARNING))
            add(FreeUpBlock.Buttons(act(FreeUpAction.PUT_BACK_GONE, n, locale, enabled = !ui.busy && ui.move == null)))
        }
        // And those whose copy could not be looked at after their move: not known, so not a delete either.
        val unlooked = ui.summary.notLookedAfter
        if (unlooked > 0) {
            val free = !ui.busy && ui.move == null
            // Put them back too, on every page: when no look can vouch for them (the list damaged, another key), it is the way out of Trash.
            add(FreeUpBlock.Note(BucketText.notLookedAfter(unlooked, locale, ui.summary.notLookedElsewhere), NoteTone.WARNING, listOf(act(FreeUpAction.LOOK_AGAIN, unlooked, locale, enabled = free), act(FreeUpAction.PUT_BACK_UNLOOKED, unlooked, locale, enabled = free))))
        }
    }

    /** A refusal's words: a bucket's own where it has them. */
    private fun refusalText(ui: FreeUpUi, r: FreeUpRefusal): String = (if (ui.bucket) BucketText.refusal(r) else null) ?: FreeUpText.refusal(r, ui.driveName)

    private fun blocked(ui: FreeUpUi, locale: Locale, zone: ZoneId): List<FreeUpBlock> = buildList {
        val refusal = ui.refusal
        if (refusal == null) {
            add(FreeUpBlock.Note(FreeUpText.COULD_NOT_READ, NoteTone.WARNING, listOf(act(FreeUpAction.TRY_AGAIN, locale = locale, enabled = !ui.busy))))
        } else {
            // Try again asks the engine: a second tap while it does nothing, and the button looks it. A bucket's page says to try again
            // when the backup has finished (13.2), so it has the button too (the page also looks again by itself).
            val a = if (ui.bucket && refusal == FreeUpRefusal.BACKUP_RUNNING) FreeUpAction.TRY_AGAIN else FreeUpText.refusalAction(refusal, ui.locationAsked)
            val action = a?.let { act(it, locale = locale, enabled = it != FreeUpAction.TRY_AGAIN || !ui.busy) }
            add(FreeUpBlock.Note(refusalText(ui, refusal), refusalTone(refusal), listOfNotNull(action)))
        }
        addAll(standing(ui, locale, zone))
    }

    /**
     * Two refusals pass by themselves (a backup or an import finishing): a calm note, not a warning. Three are what is not set up yet
     * (no drive, the cloud, a folder on the phone): nothing went wrong, so they are neutral too.
     */
    private fun refusalTone(refusal: FreeUpRefusal): NoteTone = when (refusal) {
        FreeUpRefusal.BACKUP_RUNNING, FreeUpRefusal.VAULT_IMPORT_OPEN -> NoteTone.INFO
        FreeUpRefusal.NO_DESTINATION, FreeUpRefusal.CLOUD_DESTINATION, FreeUpRefusal.ON_THIS_PHONE -> NoteTone.NEUTRAL
        else -> NoteTone.WARNING
    }

    private fun choose(ui: FreeUpUi, locale: Locale, zone: ZoneId): List<FreeUpBlock> = buildList {
        val offer = ui.offer
        val drive = ui.driveName
        addAll(standing(ui, locale, zone))
        if (offer == null) {
            add(FreeUpBlock.Note(FreeUpText.COULD_NOT_READ, NoteTone.WARNING, listOf(act(FreeUpAction.TRY_AGAIN, locale = locale, enabled = !ui.busy))))
            return@buildList
        }
        if (ui.choosing && ui.summary.verified > 0) {
            add(FreeUpBlock.Note(FreeUpText.alreadyChecked(ui.summary.verified, locale), NoteTone.NEUTRAL, listOf(act(FreeUpAction.SEE_CHECKED, locale = locale))))
        }
        if (ui.bucket) {
            addAll(chooseBucket(ui, offer, locale))
            return@buildList
        }
        if (offer.backedUp == 0) {
            // Photos in Trash or already freed are not in the library any more: that is "nothing more", never "nothing backed up".
            val done = ui.summary.freed > 0 || ui.summary.inTrash > 0
            add(FreeUpBlock.Text(if (done) FreeUpText.nothingMoreToFree(drive) else FreeUpText.nothingBackedUp(drive)))
            // What was freed already has its own note, with its button, at the top.
            if (!done) add(FreeUpBlock.Buttons(act(FreeUpAction.BACK_UP_NOW, locale = locale)))
            return@buildList
        }
        checkEnded(ui, locale)?.let { add(it) }
        if (offer.count > 0) {
            add(FreeUpBlock.Headline(SizeFormat.bytes(offer.bytes, locale), FreeUpText.chooseLead(offer.count, drive, locale)))
        } else {
            add(FreeUpBlock.Text(FreeUpText.nothingEligible(offer.kept, ui.options.effectiveAgeDays)))
        }
        // One promise in view; how a check works, the only copy and the memory card are a tap away, said as plainly as each other.
        add(FreeUpBlock.Text(FreeUpText.PROMISE))
        add(FreeUpBlock.Text(FreeUpText.explain(drive), detail = true))
        add(FreeUpBlock.Text(FreeUpText.onlyCopy(drive), detail = true))
        add(FreeUpBlock.Text(FreeUpText.cardNote(drive), detail = true))
        add(FreeUpBlock.Choices)
        val rows = KeptReason.entries.mapNotNull { r -> offer.kept[r]?.takeIf { it > 0 }?.let { FreeUpText.kept(r, it, drive, ui.options.effectiveAgeDays, locale) } }
        if (rows.isNotEmpty()) add(FreeUpBlock.Stays(rows))
        if ((offer.kept[KeptReason.COPY_JUST_WRITTEN] ?: 0) > 0) add(FreeUpBlock.Text(FreeUpText.recentCopiesHowTo(drive), quiet = true, detail = true))
        add(FreeUpBlock.Text(FreeUpText.ALWAYS_KEPT, quiet = true, detail = true))
        if (offer.count > 0) {
            add(FreeUpBlock.Buttons(act(FreeUpAction.CHECK, offer.count, locale, enabled = !ui.busy)))
            add(FreeUpBlock.Text(FreeUpText.CHECK_NOTE, quiet = true, detail = true))
        }
    }

    /**
     * Choose for a bucket (13.2): what it does, how much can be checked, the same choices, what stays and why, and the one button. A bucket
     * holds no copy only this phone can lose and is on no storage of it, so the drive's lines about those are not said.
     */
    private fun chooseBucket(ui: FreeUpUi, offer: FreeUpOffer, locale: Locale): List<FreeUpBlock> = buildList {
        if (offer.backedUp == 0) {
            val done = ui.summary.freed > 0 || ui.summary.inTrash > 0
            add(FreeUpBlock.Text(if (done) BucketText.NOTHING_MORE else BucketText.NOTHING_BACKED_UP))
            if (!done) add(FreeUpBlock.Buttons(act(FreeUpAction.BACK_UP_NOW, locale = locale)))
            return@buildList
        }
        checkEnded(ui, locale)?.let { add(it) }
        add(FreeUpBlock.Text(BucketText.LEAD))
        if (offer.count > 0) {
            add(FreeUpBlock.Headline(SizeFormat.bytes(offer.bytes, locale), BucketText.canBeChecked(offer.count, offer.bytes, locale)))
        } else {
            add(FreeUpBlock.Text(BucketText.nothingToFree(ui.options.effectiveAgeDays)))
        }
        add(FreeUpBlock.Choices)
        val rows = KeptReason.entries.mapNotNull { r -> offer.kept[r]?.takeIf { it > 0 }?.let { BucketText.kept(r, it, ui.options.effectiveAgeDays, locale) } }
        if (rows.isNotEmpty()) add(FreeUpBlock.Stays(rows))
        add(FreeUpBlock.Text(FreeUpText.ALWAYS_KEPT, quiet = true, detail = true))
        if (offer.count > 0) {
            add(FreeUpBlock.Buttons(PageAction(FreeUpAction.CHECK, BucketText.CHECK_BUTTON, enabled = !ui.busy)))
            // Each copy is read back: what that downloads, and which are only spot-checked (guard 5).
            if (offer.readBackBytes > 0) add(FreeUpBlock.Text(BucketText.download(offer.readBackBytes, locale), quiet = true))
            if (offer.spotChecked > 0) add(FreeUpBlock.Text(BucketText.spotChecked(offer.spotChecked, locale), quiet = true, detail = true))
            if (ui.options.method == CheckMethod.QUICK && offer.quickCount + offer.quickFullCount > 0) {
                add(FreeUpBlock.Text(BucketText.quickNote(offer.quickCount, offer.quickFullCount, locale), quiet = true))
            }
            add(FreeUpBlock.Text(BucketText.CHECK_NOTE, quiet = true, detail = true))
        }
    }

    /** How a check that stopped on its own reads, with "Go on" when plugging the drive back in is all it needs. */
    private fun checkEnded(ui: FreeUpUi, locale: Locale): FreeUpBlock? {
        val end: CheckEnd? = ui.check.lastEnd
        val checked = ui.summary.verified + ui.summary.noMatch.values.sum()
        val ended = (if (ui.bucket) BucketText.checkEnded(end, checked, locale) else null) ?: FreeUpText.checkEnded(end, checked, ui.driveName, locale)
        // Long reads the check left for the foreground: said, so the user knows to check again with the screen open.
        val waiting = if (ui.bucket && ui.check.waitingLong > 0) BucketText.waitingLong(ui.check.waitingLong, locale) else null
        // A Quick check that stopped itself and read everything back: said, whatever the end.
        val dropped = if (ui.bucket && ui.check.quickDropped) BucketText.QUICK_DROPPED else null
        val text = listOfNotNull(ended, waiting, dropped).joinToString(" ").ifEmpty { return null }
        val actions = when {
            FreeUpText.checkCanGoOn(end) -> listOf(act(FreeUpAction.GO_ON, locale = locale, enabled = !ui.busy))
            end == CheckEnd.LOCATION_ACCESS_LOST -> listOf(act(FreeUpAction.ALLOW_LOCATION, locale = locale))
            else -> emptyList()
        }
        return FreeUpBlock.Note(text, NoteTone.WARNING, actions)
    }

    private fun checking(ui: FreeUpUi, locale: Locale): List<FreeUpBlock> = buildList {
        val c = ui.check
        val fraction = when {
            c.bytesTotal > 0 -> (c.bytesDone.toFloat() / c.bytesTotal).coerceIn(0f, 1f)
            c.total > 0 -> (c.done.toFloat() / c.total).coerceIn(0f, 1f)
            else -> null
        }
        // Queued after a pause or a system stop is a check that starts again by itself; queued after a backup is waiting for it.
        val resuming = c.lastEnd == CheckEnd.PAUSED || c.lastEnd == CheckEnd.STOPPED
        val line = when {
            !c.running && c.queued && resuming -> FreeUpText.CHECK_RESUMING
            !c.running && c.queued -> FreeUpText.CHECK_QUEUED
            ui.bucket -> BucketText.checking(c.done, c.total, locale)
            else -> FreeUpText.checking(c.done, c.total, locale)
        }
        val queuedWhy = FreeUpText.CHECK_QUEUED_WHY.takeIf { !c.running && c.queued && !resuming }
        add(FreeUpBlock.Progress(fraction, line, queuedWhy ?: FreeUpText.checkBytes(c.bytesDone, c.bytesTotal, locale)))
        // Stop is not the page's accent: the accent says "go on", and the only button here ends the work.
        add(FreeUpBlock.Buttons(null, listOf(act(FreeUpAction.STOP_CHECK, locale = locale))))
        add(FreeUpBlock.Text(FreeUpText.CHECKING_NOTE, quiet = true))
    }

    private fun ready(ui: FreeUpUi, locale: Locale, zone: ZoneId): FreeUpPage {
        if (ui.bucket) return readyBucket(ui, locale, zone)
        val s = ui.summary
        val drive = ui.driveName
        val blocks = buildList {
            addAll(standing(ui, locale, zone))
            checkEnded(ui, locale)?.let { add(it) }
            if (s.verified > 0) {
                add(FreeUpBlock.Headline(FreeUpText.matchHeadline(s.verified, locale), FreeUpText.canLeave(s.verifiedBytes, locale)))
            } else {
                add(FreeUpBlock.Text(FreeUpText.nothingMatched(drive)))
            }
            val noMatch = s.noMatch.values.sum()
            if (noMatch > 0) {
                val actions = listOfNotNull(
                    act(FreeUpAction.BACK_UP_AGAIN, locale = locale, enabled = !ui.busy).takeIf { s.backUpAgain > 0 },
                    act(FreeUpAction.SHOW_THEM, locale = locale),
                )
                add(FreeUpBlock.Note(FreeUpText.noMatch(noMatch, locale), NoteTone.WARNING, actions))
            }
            if (s.verified > 0) {
                add(FreeUpBlock.Text(FreeUpText.READY_PROMISE))
                add(FreeUpBlock.Text(FreeUpText.readyOnlyCopy(drive, s.verified, locale), detail = true))
                FreeUpText.mediaManagement(ui.manage, s.verified, locale)?.let { line ->
                    val actions = if (ui.manage == ManageStatus.NOT_ALLOWED) listOf(act(FreeUpAction.ALLOW_MEDIA_MANAGEMENT, locale = locale)) else emptyList()
                    add(FreeUpBlock.Note(line, NoteTone.NEUTRAL, actions))
                }
                if (s.verifiedUntilMs > 0) add(FreeUpBlock.Text(FreeUpText.checkedUntil(s.verifiedUntilMs, zone, locale), quiet = true))
                add(FreeUpBlock.Buttons(act(FreeUpAction.MOVE, s.verified, locale, enabled = !ui.busy), listOf(act(FreeUpAction.CHOOSE_AGAIN, locale = locale))))
            } else {
                add(FreeUpBlock.Buttons(act(FreeUpAction.CHOOSE_AGAIN, locale = locale)))
            }
        }
        val confirm = if (ui.confirming && s.verified > 0) {
            FreeUpConfirm(
                FreeUpText.moveTitle(s.verified, locale),
                FreeUpText.moveBody(drive, ui.checkedWith),
                act(FreeUpAction.CONFIRM_MOVE, locale = locale),
                act(FreeUpAction.CANCEL_MOVE, locale = locale),
            )
        } else {
            null
        }
        return FreeUpPage(FreeUpStep.READY, blocks, confirm)
    }

    /**
     * Ready for a bucket (13.2): the verified count and size in one sentence, what was kept with a button a reason, the recovery code,
     * and Move. Back up again is not offered: a bucket's copy of an unchanged file has the same name, so a backup would find it again.
     */
    private fun readyBucket(ui: FreeUpUi, locale: Locale, zone: ZoneId): FreeUpPage {
        val s = ui.summary
        val blocks = buildList {
            addAll(standing(ui, locale, zone))
            checkEnded(ui, locale)?.let { add(it) }
            if (s.verified > 0) {
                add(FreeUpBlock.Headline(BucketText.verified(s.verified, s.verifiedBytes, locale), null))
            } else {
                add(FreeUpBlock.Text(BucketText.NOTHING_VERIFIED))
            }
            val kept = s.noMatch.values.sum()
            if (kept > 0) {
                val rows = FreeUpWhy.entries.mapNotNull { w -> s.noMatch[w]?.takeIf { it > 0 }?.let { KeptRow(w, it, BucketText.keptRow(w, it, locale)) } }
                add(FreeUpBlock.Kept(BucketText.keptCount(kept, locale), rows))
            }
            if (s.verified > 0) {
                add(FreeUpBlock.Text(FreeUpText.READY_PROMISE))
                add(FreeUpBlock.Text(BucketText.RECOVERY_CODE))
                FreeUpText.mediaManagement(ui.manage, s.verified, locale)?.let { line ->
                    val actions = if (ui.manage == ManageStatus.NOT_ALLOWED) listOf(act(FreeUpAction.ALLOW_MEDIA_MANAGEMENT, locale = locale)) else emptyList()
                    add(FreeUpBlock.Note(line, NoteTone.NEUTRAL, actions))
                }
                if (s.verifiedUntilMs > 0) add(FreeUpBlock.Text(FreeUpText.checkedUntil(s.verifiedUntilMs, zone, locale), quiet = true))
                add(FreeUpBlock.Buttons(PageAction(FreeUpAction.MOVE, BucketText.moveButton(s.verified, locale), enabled = !ui.busy), listOf(act(FreeUpAction.CHOOSE_AGAIN, locale = locale))))
            } else {
                add(FreeUpBlock.Buttons(act(FreeUpAction.CHOOSE_AGAIN, locale = locale)))
            }
        }
        val confirm = if (ui.confirming && s.verified > 0) {
            FreeUpConfirm(FreeUpText.moveTitle(s.verified, locale), BucketText.moveBody(ui.checkedWith, s.verified, s.verifiedSpot, locale, s.verifiedQuick), act(FreeUpAction.CONFIRM_MOVE, locale = locale), act(FreeUpAction.CANCEL_MOVE, locale = locale))
        } else {
            null
        }
        return FreeUpPage(FreeUpStep.READY, blocks, confirm)
    }

    private fun moving(ui: FreeUpUi, locale: Locale): List<FreeUpBlock> {
        val m = ui.move ?: MoveRun()
        val fraction = if (m.total > 0) (m.moved.toFloat() / m.total).coerceIn(0f, 1f) else null
        return buildList {
            add(FreeUpBlock.Progress(fraction, FreeUpText.moving(m.moved, m.total, locale), if (m.stopping) FreeUpText.STOPPING else null))
            add(FreeUpBlock.Buttons(null, listOf(act(FreeUpAction.STOP_MOVE, locale = locale, enabled = !m.stopping))))
            // Staying is what the owner must do now, so it is in view; why the count can drop is behind the row.
            add(FreeUpBlock.Text(FreeUpText.MOVING_STAY))
            add(FreeUpBlock.Text(FreeUpText.MOVING_NOTE, quiet = true, detail = true))
        }
    }

    /** Whether a move that ended this way can be tried again from the checked items that are left. */
    private fun canMoveAgain(r: MoveResult): Boolean = when (r.end) {
        MoveEnd.DECLINED, MoveEnd.STOPPED, MoveEnd.COULD_NOT_ASK, MoveEnd.DESTINATION_GONE, MoveEnd.BUSY -> true
        // Every batch was asked and some were left (more than Android takes in one go): the rest wait for another tap.
        MoveEnd.DONE -> r.notMoved > 0
        MoveEnd.NO_ANSWER, MoveEnd.DESTINATION_CHANGED, MoveEnd.LOCATION_ACCESS_LOST, MoveEnd.NO_ROOM, MoveEnd.NOTHING_TO_MOVE -> false
    }

    private fun result(ui: FreeUpUi, r: MoveResult, locale: Locale, zone: ZoneId): List<FreeUpBlock> = buildList {
        val drive = ui.driveName
        val s = ui.summary
        // Photos waiting for Android, as the journal shows them now, once a read after the move has succeeded (-1: none has).
        val waitingNow = s.moving > 0 && ui.resultInTrash >= 0
        // Nothing waits for Android any more: a read after the move shows none (the summary from before the move is not a read of it).
        val nothingWaits = s.moving == 0 && ui.resultInTrash >= 0
        // The move got no answer, or left photos with Android, and a read after it shows they are not there any more: they settled, into
        // Trash after a late Allow, and what the move said (the counts it saw, "Waiting for Android") no longer says how it ended.
        val waited = r.end == MoveEnd.NO_ANSWER || r.waiting > 0
        val settledLate = waited && nothingWaits
        // Put them back is offered while the journal holds photos of a move that has a batch, in Trash or still with Android.
        val putBackOffered = r.batch.isNotEmpty() && (r.moved > 0 || waited) && (s.inTrash > 0 || s.moving > 0)
        // The headline is a live region: a person using a screen reader hears how the move ended without looking for it.
        when {
            // A move that threw says that it stopped and where to look, with no count (a difference of two reads of the journal is not
            // this move's), and "Waiting for Android" only while a read AFTER the move shows photos waiting now: this is built again with
            // each read, and the summary from before the move (when both reads after it failed) is not a read of the journal.
            ui.moveFailed -> add(FreeUpBlock.Headline(FreeUpText.moveStoppedHeadline(waitingNow = waitingNow), null, live = true))
            r.moved > 0 -> {
                // Some of them left Trash since (put back, or emptied): what is said to be freed is what is there now, not the move's figure.
                // The engine's count for this move's own items when a put back of it said one (the note is dropped when the journal changes
                // after it). The journal's bytes are this move's only when the journal holds no more than its own items left; with older
                // items in Trash too the figure would be theirs as well (it could even grow), so the count is said and no bytes. With no
                // put back, a journal that is not what it was when the move ended (a Restore or a delete in the Trash screen) says nothing
                // of how much will be free: the headline stands alone.
                val ownLeft = ui.putBack?.takeIf { r.batch.isNotEmpty() && it.batch == r.batch && it.left > 0 }?.left
                // A batch that settled late is in Trash too, so the move's figure (its first batches' bytes and date) is not the Trash's.
                val changedSince = ui.resultInTrash >= 0 && ui.resultInTrash != s.inTrash || settledLate
                val putBackLeft = ownLeft != null && ownLeft < r.moved
                val sub = when {
                    // After a put back that left some: the headline is what is in Trash now, and the move is its history.
                    putBackLeft -> listOfNotNull(
                        FreeUpText.inTrashNowWillBeFree(s.inTrashBytes, s.trashEndsSec, zone, locale).takeIf { s.inTrash in 1..ownLeft!! },
                        FreeUpText.wereMoved(r.moved, locale),
                    ).joinToString(" ")
                    changedSince -> null
                    ownLeft == null && s.inTrash in 1 until r.moved -> FreeUpText.inTrashNowWillBeFree(s.inTrashBytes, s.trashEndsSec, zone, locale)
                    else -> FreeUpText.willBeFree(r.movedBytes, r.trashEndsSec, zone, locale)
                }
                val big = if (putBackLeft) FreeUpText.stillInTrashHeadline(ownLeft!!, locale) else FreeUpText.movedHeadline(r.moved, locale)
                add(FreeUpBlock.Headline(big, sub, live = true))
            }
            // Android has not answered, or photos are still with it: they may be in Trash already, so "nothing was moved" would be a claim.
            // Once a read shows that nothing waits any more they have settled, and where to look is all that is known.
            waited -> add(
                if (settledLate) {
                    FreeUpBlock.Headline(FreeUpText.MAY_BE_IN_TRASH, FreeUpText.putBackFindsThem(r.changed).takeIf { putBackOffered }, live = true)
                } else {
                    FreeUpBlock.Headline(FreeUpText.WAITING_FOR_ANDROID, null, live = true)
                },
            )
            r.landedEarlier > 0 -> add(FreeUpBlock.Headline(FreeUpText.NOTHING_NEW_MOVED, null, live = true))
            else -> add(FreeUpBlock.Headline(FreeUpText.nothingMoved(), null, live = true))
        }
        // A photo that changed before its move was seen and was not put back is in Trash with no checked copy: said straight under the headline,
        // in the page's loudest tone, and the page does not invite emptying Trash while it stands.
        if (r.changed > 0) add(FreeUpBlock.Note(FreeUpText.changedAfterCheck(r.changed, locale), NoteTone.WARNING))
        // A copy gone from the bucket after the move is as loud, with its own Put them back.
        addAll(gone(ui, locale, ofResult = true))
        // And photos Free up space may have moved to Trash after they changed (an earlier request's Allow it could not take as its own),
        // said once: the journal's count when a read after the move has it, else the one before the move and this move's own.
        val changedThenTrashed = s.changedThenTrashed + if (ui.resultInTrash >= 0) 0 else r.changedThenTrashed
        if (changedThenTrashed > 0) add(FreeUpBlock.Note(FreeUpTrashText.changedThenTrashed(changedThenTrashed, s.changedThenTrashedEndsSec, ui.nowMs, locale, zone), NoteTone.WARNING))
        // What "Put them back" said when some are still in Trash (the result stays, with its button, for the rest).
        val inTrashNow = !ui.moveFailed && r.moved + r.landedEarlier > 0
        // A changed photo that was moved before its change was seen, and whose Restore was declined, is in Trash with no checked copy.
        val trashHoldsSome = inTrashNow || r.changed > 0 || ui.moveFailed || settledLate
        addAll(notices(ui, locale, trashAction = !trashHoldsSome))
        val ended = when {
            ui.moveFailed -> FreeUpText.MOVE_STOPPED_NOTE
            r.end == MoveEnd.NO_ANSWER && nothingWaits -> null
            else -> (if (ui.bucket) BucketText.moveEnded(r) else null) ?: FreeUpText.moveEnded(r, drive, s.verifiedUntilMs, zone, locale)
        }
        if (ended != null) {
            // What the user chose (no, Stop) and what only needs time is not a warning; what went wrong is.
            val tone = if (ui.moveFailed) NoteTone.WARNING else when (r.end) {
                MoveEnd.NO_ANSWER, MoveEnd.DONE -> NoteTone.INFO
                MoveEnd.DECLINED, MoveEnd.STOPPED -> NoteTone.NEUTRAL
                else -> NoteTone.WARNING
            }
            // The list could not be read is as much a refusal as a drive that is gone: the confirm cannot come up (the page is not Ready).
            val refused = ui.refusal != null || ui.couldNotRead
            val buttons = endActions(r, s.verified, ui.busy, refused, locale)
            add(FreeUpBlock.Note(ended, tone, buttons))
            // A move-again button that looks off says why, under the ending: the same line the Blocked page says.
            if (refused && buttons.any { it.action != FreeUpAction.ALLOW_LOCATION }) {
                val refusal = ui.refusal
                add(if (refusal == null) FreeUpBlock.Note(FreeUpText.COULD_NOT_READ_LIST, NoteTone.WARNING) else FreeUpBlock.Note(refusalText(ui, refusal), refusalTone(refusal)))
            }
        }
        // A move that threw has no counts to list: nothing of what it says is a figure of its own.
        // What waits for Android is what the journal holds now: after an Allow that landed, "has not answered" and "N are waiting" are false.
        if (!ui.moveFailed) {
            val counted = if (nothingWaits) r.copy(waiting = 0) else r
            (if (ui.bucket) BucketText.leftLines(counted, locale) else FreeUpText.leftLines(counted, drive, locale)).forEach { add(FreeUpBlock.Text(it)) }
        }
        if (settledLate && r.moved > 0 && putBackOffered) add(FreeUpBlock.Text(FreeUpText.waitingSettled(r.changed)))
        // What an earlier request of ours put in Trash is there too: the way to Trash is offered for it as well.
        // Not after a put back (the owner just undid it: the way to delete is no news), and not beside changed photos (the page asks for Restore).
        // Nor beside photos whose copy is gone from the bucket, or could not be looked at after the move, or that may have changed.
        if (inTrashNow && r.changed == 0 && ui.putBack == null && s.copyGone == 0 && s.notLookedAfter == 0 && r.notLookedAfter == 0 && changedThenTrashed == 0) add(FreeUpBlock.Text(if (ui.bucket) BucketText.DONE else FreeUpText.emptyTrashNow()))
        // The accent does not lead to the one step that cannot be undone. Where the page itself sends the owner to Trash (an error, photos that
        // settled late) Open Trash leads; on a clean result it is Done. Changed photos do not send there: the page cannot tell whether they
        // are in Trash or still on the phone. Put them back is the first of the outlined buttons, before Open Trash, and Done (filled) is the
        // last: the only button that lets go of the targeted undo is not the first in reach.
        val leadsToTrash = ui.moveFailed || settledLate
        val primary = when {
            leadsToTrash -> act(FreeUpAction.OPEN_TRASH, locale = locale)
            trashHoldsSome -> act(FreeUpAction.DONE, locale = locale)
            else -> null
        }
        val secondary = buildList {
            if (putBackOffered) {
                add(act(FreeUpAction.PUT_BACK, locale = locale, enabled = !ui.busy && ui.putBack?.takeIf { it.batch == r.batch }?.waits != true))
            }
            if (trashHoldsSome && !leadsToTrash) add(act(FreeUpAction.OPEN_TRASH, locale = locale))
            if (primary?.action != FreeUpAction.DONE) add(act(FreeUpAction.DONE, locale = locale))
        }
        add(FreeUpBlock.Buttons(primary, secondary, primaryLast = primary?.action == FreeUpAction.DONE))
    }

    /**
     * The button on an ending line that can be tried again: "Move to Trash" after a no, "Go on" after Stop, "Try again" when Android could
     * not be asked. [refused]: the engine refuses the drive now (a backup running, an import open), or the list could not be read, so the
     * confirm it opens cannot come up (the page is not Ready) and a tap would do nothing: the button looks off until the refusal is gone,
     * and the page says why under the ending.
     */
    private fun endActions(r: MoveResult, verified: Int, busy: Boolean, refused: Boolean, locale: Locale): List<PageAction> {
        if (r.end == MoveEnd.LOCATION_ACCESS_LOST) return listOf(act(FreeUpAction.ALLOW_LOCATION, locale = locale, enabled = !busy))
        if (!canMoveAgain(r) || verified <= 0) return emptyList()
        val a = when (r.end) {
            MoveEnd.DECLINED, MoveEnd.DONE -> FreeUpAction.MOVE
            MoveEnd.STOPPED -> FreeUpAction.GO_ON
            else -> FreeUpAction.TRY_AGAIN
        }
        // A second tap while something runs does nothing: the button looks it.
        return listOf(PageAction(a, if (a == FreeUpAction.MOVE) FreeUpText.actionLabel(a, verified, locale) else FreeUpText.actionLabel(a, 0, locale), enabled = !busy && !refused))
    }
}

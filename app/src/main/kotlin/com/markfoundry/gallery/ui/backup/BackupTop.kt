package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.BackupWorkState
import com.markfoundry.gallery.backup.NotKnown
import com.markfoundry.gallery.domain.SizeFormat
import java.util.Locale

/**
 * The top card of the Backup page: which one state the backup is in, said in one sentence, and the one thing to do about it.
 * Pure, so each state and its words are unit tests ([BackupTopTest]); the page draws it.
 */
internal object BackupTop {
    /** In the order they win: work that goes or waits first (its Stop must stay in reach), then what keeps a backup from starting, then the count. */
    enum class Kind { RUNNING, WAITING, KEY_MISSING, OFF, NO_ACCESS, NOT_CONNECTED, CHECKING, VAULT, NOT_KNOWN, UNUSABLE, DRIVE_UNUSABLE, TO_DO, DONE }

    /** The one button of a state that has no run to start or stop. */
    enum class Fix(val label: String) { TURN_ON("Turn on"), SET_UP("Set up again"), CHOOSE("Choose it again") }

    fun kind(isCloud: Boolean, hasKey: Boolean, allowed: Boolean, dest: DestState, work: BackupWorkState, counted: Boolean, heldByVault: Boolean, pending: Int, notKnown: NotKnown? = null): Kind = when {
        work.running -> Kind.RUNNING
        work.queued -> Kind.WAITING
        isCloud && !hasKey -> Kind.KEY_MISSING
        isCloud && !allowed -> Kind.OFF
        dest == DestState.NO_ACCESS -> Kind.NO_ACCESS
        dest == DestState.NOT_CONNECTED -> Kind.NOT_CONNECTED
        !counted || dest == DestState.CHECKING -> Kind.CHECKING
        heldByVault -> Kind.VAULT
        notKnown == NotKnown.LOST_LIST -> Kind.NOT_KNOWN
        notKnown == NotKnown.LIBRARY -> if (isCloud) Kind.UNUSABLE else Kind.DRIVE_UNUSABLE
        pending > 0 -> Kind.TO_DO
        else -> Kind.DONE
    }

    /** The sentence of a state that is not a run: a run's own sentence is [running], a waiting one's is the page's queued line. */
    fun headline(kind: Kind, pending: Int, partial: Boolean, locale: Locale = Locale.getDefault(), removed: Int = 0): String = when (kind) {
        Kind.KEY_MISSING -> "The key is missing on this phone"
        Kind.OFF -> "Backup is off"
        Kind.NO_ACCESS -> "Cannot write to this drive any more"
        Kind.NOT_CONNECTED -> "Drive not connected"
        Kind.CHECKING -> "Checking what is backed up"
        Kind.VAULT -> BackupMessages.VAULT_FIRST
        Kind.NOT_KNOWN -> "Could not check what is backed up"
        Kind.UNUSABLE -> CloudText.FORMAT_UNAVAILABLE_TITLE
        Kind.DRIVE_UNUSABLE -> BackupMessages.UNUSABLE_TITLE
        else -> BackupPageText.pending(pending, locale, partial, removed)
    }

    /** The files deleted from the cloud and left out, said wherever the count of what waits is said: never hidden behind "backed up". */
    fun removed(kind: Kind, removed: Int, locale: Locale = Locale.getDefault()): String =
        if (kind == Kind.TO_DO || kind == Kind.DONE) BackupPageText.removedLine(removed, locale) else ""

    /** The line under the sentence, or "" for none. [lastBackup]: when the last run ended, as the page words it. */
    fun detail(kind: Kind, pending: Int, lastBackup: String, locale: Locale = Locale.getDefault()): String = when (kind) {
        Kind.KEY_MISSING -> "Try again or restart the phone first. If the key stays missing, set up this cloud again; if the setup says the key cannot be opened, use Stop using first."
        Kind.OFF -> "Nothing is sent or read until you turn it on."
        Kind.NO_ACCESS -> "Choose the drive again to go on backing up."
        Kind.NOT_CONNECTED -> if (pending > 0) "${BackupPageText.pending(pending, locale)}. Plug it in to back up." else "Plug it in to back up."
        Kind.VAULT -> "Nothing is copied until then."
        Kind.TO_DO, Kind.DONE, Kind.NOT_KNOWN -> lastBackup
        Kind.UNUSABLE -> CloudText.FORMAT_UNAVAILABLE_BODY
        Kind.DRIVE_UNUSABLE -> BackupMessages.UNUSABLE_BODY
        else -> ""
    }

    fun fix(kind: Kind): Fix? = when (kind) {
        Kind.KEY_MISSING -> Fix.SET_UP
        Kind.OFF -> Fix.TURN_ON
        Kind.NO_ACCESS -> Fix.CHOOSE
        else -> null
    }

    /** "Back up now" is offered only where a tap can start a run: not while the page still counts, and not where something else must be done first. A run also rewrites a damaged list of lost files. */
    fun offersBackUp(kind: Kind): Boolean = kind == Kind.NOT_KNOWN || kind == Kind.TO_DO || kind == Kind.DONE

    /** With files waiting the button is the page's main one; with nothing to do it is a quiet one. */
    fun primary(kind: Kind): Boolean = kind != Kind.DONE

    /** When the next backup starts without a tap, said only while nothing runs or waits. [auto]: the cloud's automatic backup, or a drive's start when the app opens. */
    fun next(kind: Kind, isCloud: Boolean, auto: Boolean): String = when {
        kind != Kind.TO_DO && kind != Kind.DONE -> ""
        !auto -> "Starts only when you tap Back up now."
        isCloud -> "Next: by itself, while charging on Wi-Fi."
        else -> "Next: when you open the app with the drive plugged in."
    }

    const val GETTING_READY = "Getting ready"

    /** "Backing up 12 of 214". */
    fun running(w: BackupWorkState, locale: Locale = Locale.getDefault()): String =
        if (w.total <= 0) GETTING_READY else "Backing up ${SizeFormat.count(w.done.coerceIn(0, w.total), locale)} of ${SizeFormat.count(w.total, locale)}"

    /** "40.0 MB of 1.2 GB", or "" while the sizes are not known. */
    fun runningDetail(w: BackupWorkState, locale: Locale = Locale.getDefault()): String =
        if (w.total <= 0 || w.bytesTotal <= 0) "" else "${SizeFormat.bytes(w.bytesDone.coerceIn(0, w.bytesTotal), locale)} of ${SizeFormat.bytes(w.bytesTotal, locale)}"
}

/**
 * What the card shows of a run's progress, so that it never goes back while a backup goes on. A long backup runs in turns, and each turn
 * counts only what is still left: its "done" starts at 0 again and its total is smaller. Shown as it comes, the bar would fall back to
 * empty at every turn. This adds up the turns it has seen and never shows less than it showed. Display only: the run's own counters are
 * not changed. One per open page; it starts over when no work is left.
 */
internal class RunProgress {
    private var baseDone = 0
    private var baseBytes = 0L
    private var lastDone = 0
    private var lastBytes = 0L
    private var shown = BackupWorkState()
    private var shownFraction = 0f

    /** [w] as it is shown: with the earlier turns of this backup added, and never under what was shown before. */
    fun show(w: BackupWorkState): BackupWorkState {
        if (!w.active) {
            baseDone = 0
            baseBytes = 0
            lastDone = 0
            lastBytes = 0
            shown = BackupWorkState()
            shownFraction = 0f
            return w
        }
        // Between two turns the work only waits and counts nothing: what was shown stays.
        if (w.total <= 0) return w.copy(done = shown.done, total = shown.total, bytesDone = shown.bytesDone, bytesTotal = shown.bytesTotal)
        if (w.done < lastDone || w.bytesDone < lastBytes) {
            baseDone += lastDone
            baseBytes += lastBytes
        }
        lastDone = w.done
        lastBytes = w.bytesDone
        val done = maxOf(baseDone + w.done, shown.done)
        val bytes = maxOf(baseBytes + w.bytesDone, shown.bytesDone)
        shown = w.copy(
            done = done,
            total = maxOf(baseDone + w.total, done),
            bytesDone = bytes,
            bytesTotal = if (w.bytesTotal > 0) maxOf(baseBytes + w.bytesTotal, bytes) else 0,
        )
        return shown
    }

    /** How far the bar goes for what [show] returned: never back. */
    fun fraction(shownWork: BackupWorkState): Float {
        if (!shownWork.active) return 0f
        shownFraction = maxOf(shownFraction, BackupPageText.fraction(shownWork))
        return shownFraction
    }
}

package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.DatePatterns
import com.markfoundry.gallery.domain.DateSkeleton
import com.markfoundry.gallery.vault.ExportOutcome
import com.markfoundry.gallery.vault.FileImportResult
import com.markfoundry.gallery.vault.ImportResult
import com.markfoundry.gallery.vault.MoveOutResult
import com.markfoundry.gallery.vault.PinRules
import com.markfoundry.gallery.vault.UnlockResult
import com.markfoundry.gallery.vault.Vault
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * Vault wording from DESIGN 5.28 to 5.33, as plain functions (unit-tested). Claims stay what the engine does: the
 * words "secure", "safe", "military-grade" and "unbreakable" never appear (5.28), and nothing says the PIN opens an
 * export file (it does not).
 */
object VaultCopy {
    fun uninstallWarning(appName: String) =
        "If you uninstall $appName or clear its data, the Vault is deleted with it. Export a copy first."

    fun exportWarning(appName: String) =
        "Uninstalling $appName, clearing its data or resetting the phone deletes the Vault. Android does not back it up. An export file is the only copy you control."

    const val SEPARATE_PIN = "This is separate from your phone's PIN."
    const val RECOVERY_INTRO = "If you forget your PIN, this code is the only way to open the Vault. ${AppInfo.NAME} cannot reset it for you."
    const val COPIED = "Copied. Paste it somewhere only you can reach."
    /** Under Copy on the recovery code page: what clearing does, and what it cannot reach. */
    const val CLIPBOARD_NOTE = "Copy puts the code on the clipboard, which is cleared after 1 minute. Your keyboard may keep its own copy."
    const val LAST_FOUR_MISMATCH = "That does not match the end of the code"
    const val BIOMETRIC_CHANGED = "Fingerprints changed on this phone. Enter your PIN to turn fingerprint unlock back on."
    const val DAMAGED_FILE = "This file is damaged or is not a Vault export"
    const val DAMAGED_ITEM = "This item is damaged and cannot be opened."
    /** The viewer could not draw or play an item whose stored file is fine: never a reason to delete it. */
    const val CANNOT_SHOW_ITEM = "Cannot show this item here."
    const val TRASH_NOTE = "The originals are in Trash for 30 days. Empty Trash to remove them from this phone sooner."

    fun pinProblem(p: PinRules.Problem): String = when (p) {
        PinRules.Problem.TOO_SIMPLE -> "Choose a PIN that is harder to guess"
        PinRules.Problem.WRONG_LENGTH, PinRules.Problem.NOT_DIGITS -> "Enter 6 digits"
    }

    /** "Try again in 30 seconds", "... in 2 minutes" (rounded up). */
    fun waitText(ms: Long): String {
        val sec = ((ms + 999) / 1000).coerceAtLeast(1)
        return if (sec < 60) "Try again in $sec second${s(sec)}" else ((sec + 59) / 60).let { "Try again in $it minute${s(it)}" }
    }

    /** Under the Dot lockout counter, which already shows the time left: why the keys are off, with no second countdown. */
    const val LOCKOUT_REASON = "Too many wrong PINs. Try again when the counter reaches zero"

    /** The time left as a clock ("0:30", "2:05"), rounded up to the second: the Dot lockout counter. */
    fun countdown(ms: Long): String {
        val sec = ((ms + 999) / 1000).coerceAtLeast(0)
        return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
    }

    /** A PIN try is refused while its count cannot be written: the recovery code is not counted, so it still works. */
    const val NO_SPACE_PIN = "Free up space to try your PIN, or use your recovery code"
    const val NOT_RECORDED_PIN = "Could not record this try. Try again."
    fun pinNotSaved(outOfSpace: Boolean) =
        if (outOfSpace) "Could not save the new PIN. Free up space and try again." else "Could not save the new PIN. Try again."

    fun unlockMessage(r: UnlockResult): String? = when (r) {
        UnlockResult.Opened, UnlockResult.NotSetUp -> null
        is UnlockResult.WrongPin -> if (r.waitMs > 0) "Wrong PIN. ${waitText(r.waitMs)}." else "Wrong PIN"
        is UnlockResult.Wait -> waitText(r.remainingMs)
        UnlockResult.PinUnavailable -> "This phone can no longer check your PIN. Use your recovery code."
        is UnlockResult.NotRecorded -> if (r.outOfSpace) NO_SPACE_PIN else NOT_RECORDED_PIN
        UnlockResult.Wiped -> "Too many wrong PINs. The Vault was deleted."
        is UnlockResult.BadCode -> "That code has a typo. Check each group of 4."
        UnlockResult.WrongCode -> "That recovery code does not open this Vault."
        UnlockResult.BiometricFailed -> "Fingerprint unlock did not work. Enter your PIN."
        UnlockResult.Damaged -> DAMAGED_TITLE
    }

    /** The import summary lines, most important first. */
    fun importSummary(r: ImportResult): List<String> {
        r.notEnoughSpace?.let { return listOf("Not enough free space. Needs ${size(it.neededBytes)}, ${size(it.freeBytes)} free.") }
        val lines = ArrayList<String>()
        val inVault = r.moved + r.awaitingTrash + r.keptBoth
        if (r.interrupted) lines += "The Vault locked before adding finished. Open it again to finish."
        if (r.left > 0) {
            lines += "$inVault item${s(inVault)} moved. ${r.left} ${were(r.left)} left in your library."
        } else if (!r.interrupted) {
            lines += "$inVault item${s(inVault)} ${are(inVault)} in the Vault"
        }
        if (r.moved > 0) lines += TRASH_NOTE
        if (r.awaitingTrash > 0) lines += "${r.awaitingTrash} original${s(r.awaitingTrash)} ${are(r.awaitingTrash)} still in your library. Move them to Trash from the Vault."
        if (r.keptBoth > 0) lines += "${r.keptBoth} original${s(r.keptBoth)} stayed in your library too, because the copy might not match it exactly."
        if (r.failed.isNotEmpty()) lines += "${r.failed.size} item${s(r.failed.size)} could not be verified and ${if (r.failed.size == 1) "was" else "were"} left in your library"
        return lines
    }

    fun exportMessage(o: ExportOutcome): String = when (o) {
        is ExportOutcome.Saved -> "Export saved. ${o.items} item${s(o.items)}, ${size(o.bytes)}. Keep this file somewhere other than this phone."
        is ExportOutcome.Failed -> "The export did not finish. The Vault is unchanged."
        ExportOutcome.Stopped -> "Export stopped. The Vault is unchanged."
    }

    fun fileImportMessage(r: FileImportResult): String = when (r) {
        is FileImportResult.Imported -> "Added ${r.added} item${s(r.added)}" + if (r.duplicates > 0) ". ${r.duplicates} already in the Vault." else "."
        is FileImportResult.Damaged -> DAMAGED_FILE
        FileImportResult.WrongSecret -> "That code or passphrase does not open this file."
        is FileImportResult.Stopped -> "Stopped. Added ${r.added} item${s(r.added)}."
    }

    /**
     * A lock can cut a move out short ([MoveOutResult.stopped]): what was not moved stayed in the Vault. When nothing
     * moved the message leads with that, so it never reads as "Moved".
     */
    fun moveOutMessage(r: MoveOutResult): String = if (r.moved == 0 && r.failed.isNotEmpty()) {
        val n = r.failed.size
        "Could not move $n item${s(n)} back to your library. ${if (n == 1) "It is" else "They are"} still in the Vault."
    } else {
        "Moved ${r.moved} item${s(r.moved)} back to your library" + when {
            r.failed.isNotEmpty() -> ". ${r.failed.size} stayed in the Vault."
            r.stopped -> ". Stopped: the rest stayed in the Vault."
            else -> ""
        }
    }

    /** Only one long task runs at a time (moving, exporting, adding from a file). */
    const val BUSY = "Wait for the current task to finish"
    const val BUSY_ADD = "Wait for the current task to finish, then add them again"

    fun deleteTitle(n: Int) = "Delete $n item${s(n)} from the Vault?"
    const val DELETE_BODY = "They are not in Trash. This cannot be undone."

    /** TalkBack label for a grid tile: "Vault item, photo, 24 December 2026". */
    fun tileLabel(isVideo: Boolean, takenMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "Vault item, ${if (isVideo) "video" else "photo"}" + if (takenMs > 0) ", ${date(takenMs, zone, locale)}" else ""

    fun date(ms: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DatePatterns.formatter(DateSkeleton.DAY_MONTH_YEAR_LONG, locale).format(Instant.ofEpochMilli(ms).atZone(zone))

    fun lockLabel(seconds: Int): String = when {
        seconds <= 0 -> "Right away"
        seconds < 60 -> "After $seconds seconds"
        else -> (seconds / 60).let { "After $it minute${s(it)}" }
    }

    /** "86 items, 1.2 GB". */
    fun countAndSize(items: Int, bytes: Long) = "$items item${s(items)}, ${size(bytes)}"

    // ---- Setup, unlock, PIN (5.28, 5.30) ----

    const val SETUP_TITLE = "A locked place for photos"
    const val SETUP_BODY = "Photos you move here are encrypted on this phone and leave your library. Opening the Vault needs your PIN or fingerprint."
    const val CHOOSE_PIN = "Choose a 6-digit PIN"
    const val CONFIRM_TITLE = "Enter the PIN again"
    const val PIN_MISMATCH = "The PINs did not match. Try again."
    const val BIOMETRIC_ROW = "Unlock with fingerprint or face"
    const val BIOMETRIC_ROW_BODY = "Your PIN always works too"
    const val STOP_SETUP = "Stop setting up the Vault?"
    const val STOP_SETUP_BODY = "Nothing is saved until you create the Vault."
    const val UNLOCK_TITLE = "Vault is locked"
    const val UNLOCK_BODY = "Enter your 6-digit PIN"
    const val USE_RECOVERY = "Use recovery code"
    const val RECOVERY_ENTRY_TITLE = "Open with your recovery code"
    const val RECOVERY_ENTRY_BODY = "Type the 32 characters of your recovery code. The dashes are added for you."
    const val NEW_PIN_TITLE = "Choose a new PIN"
    const val NEW_PIN_BODY = "You opened the Vault with your recovery code. Choose a new PIN to keep using it."
    const val PROMPT_TITLE = "Open Vault"
    const val PROMPT_NEGATIVE = "Use PIN"
    const val ENROLL_TITLE = "Turn on fingerprint unlock"

    fun step(n: Int, of: Int) = "$n of $of"

    /** What TalkBack says for the dots: how many digits, never which. */
    fun pinDotsLabel(entered: Int, length: Int) = "PIN, $entered of $length digits entered"

    // ---- Damaged key file ----

    const val DAMAGED_TITLE = "The Vault cannot be opened"
    const val DAMAGED_BODY =
        "Its key file on this phone is damaged. That file is what your PIN, fingerprint and recovery code unlock, so none of them can open the items now, and ${AppInfo.NAME} cannot repair it."
    const val DAMAGED_EXPORT =
        "If you saved an export file, start a new Vault, choose Import from export file and enter the recovery code or passphrase the file was made with."
    const val DAMAGED_START_OVER = "Start a new Vault"
    const val DAMAGED_CONFIRM_TITLE = "Delete the damaged Vault?"
    const val DAMAGED_CONFIRM_BODY = "Its items cannot be opened and are deleted for good. Export files saved elsewhere are not touched."
    const val DAMAGED_CONFIRM = "Delete and start over"

    // ---- Recovery code (5.29) ----

    const val RECOVERY_TITLE = "Save your recovery code"
    const val CONFIRM_LAST_FOUR = "Type the last 4 characters to confirm you saved it"
    const val CREATE = "Create Vault"
    const val CREATE_FAILED = "Could not create the Vault. Free up some space and try again."
    const val RECOVERY_FILE_NAME = "${AppInfo.SLUG}-vault-recovery.txt"
    const val RECOVERY_SAVED = "Saved the recovery code to a file"
    const val NEW_CODE_LEAVE = "Leave without saving the new code?"
    const val NEW_CODE_LEAVE_BODY = "Your old code still works. No change was made."
    const val NEW_CODE_UNSAVED = "The new recovery code was not saved. Your old one still works."
    const val NEW_CODE_SAVED = "New recovery code is ready. The old one no longer works."
    fun codeNote(note: Vault.CodeNote): String = when (note) {
        Vault.CodeNote.Unsaved -> NEW_CODE_UNSAVED
        Vault.CodeNote.Saved -> NEW_CODE_SAVED
    }

    const val NEW_CODE_NOT_SAVED = "Could not save the new code. Your old code still works. Try again."

    /** The text of "Save as file": the code, the date and one line saying what it is. */
    fun recoveryFile(code: String, createdMs: Long, appName: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()) =
        "$code\n${date(createdMs, zone, locale)}\nRecovery code for the Vault in $appName on this phone.\n"

    // ---- Grid (5.31) ----

    const val EMPTY_TITLE = "Nothing in the Vault yet"
    const val EMPTY_BODY = "Add photos and videos to lock them away from your library and other apps."
    const val TIP = "Tip: in ${AppInfo.NAME}, select photos, open More and choose Move to Vault."

    /** The reminder card: until the first export, and again once 50 items were added since the last one. */
    fun exportReminder(appName: String, added: Int, everExported: Boolean): String =
        if (!everExported) {
            "Not exported yet. If $appName is uninstalled, these are gone."
        } else {
            "$added item${s(added)} added since your last export. If $appName is uninstalled, ${if (added == 1) "it is" else "they are"} gone."
        }

    fun pendingImport(n: Int) = "Finish adding $n item${s(n)}?"

    fun deleted(n: Int) = "Deleted $n item${s(n)} from the Vault"

    fun copiedOut(r: MoveOutResult): String =
        "Saved ${r.moved} cop${if (r.moved == 1) "y" else "ies"} to your library" + when {
            r.failed.isNotEmpty() -> ". ${r.failed.size} could not be saved."
            r.stopped -> ". Stopped before the rest."
            else -> ""
        }

    // ---- Import (5.32) ----

    fun moving(total: Int) = "Moving $total item${s(total)}"

    fun ofTotal(done: Int, total: Int) = "$done of $total"

    const val CHECK_COPIED = "Copied and encrypted"
    const val CHECK_VERIFIED = "Checked against original"
    const val CHECK_TRASHED = "Originals moved to Trash"
    const val KEEP_OPEN = "Keep the app open. The screen stays on until this ends, and you can stop safely at any point."
    const val STOP_ADDING = "Stop adding?"
    const val STOP_ADDING_BODY = "Items already copied and checked go into the Vault. The rest stay in your library."

    /** Announced every 10% (5.32). */
    fun progressSpoken(verb: String, tenth: Int) = "$verb, ${tenth * 10} percent"

    // ---- Export (5.33) ----

    const val EXPORT_TITLE = "Export Vault"
    const val EXPORT_WARNING_TITLE = "The Vault lives only inside this app"
    const val EXPORT_FILE = "Export file"
    const val CHOOSE_WHERE = "Choose where to save"
    const val IMPORT_FILE = "Import an export file"
    const val CHECKING_FILE = "Checking the file"
    const val PASSPHRASE_ROW = "Add a passphrase"
    const val PASSPHRASE_BODY = "Lets the file open without the recovery code. At least 12 characters, not only digits."
    const val PASSPHRASE_WEAK = "Use at least 12 characters with at least 6 different ones, not only digits"

    /**
     * Honest about what opens the file: the export never opens with the PIN (it leaves the phone, where nothing limits
     * guesses), only with the recovery code or the passphrase given when it was made.
     */
    fun exportFileBody(items: Int, bytes: Long) =
        "One encrypted file with all $items item${s(items)} (${size(bytes)}). It opens only with your recovery code, or with a passphrase if you add one."

    /** "Last export: never" or "Last export: 24 December 2026, 86 items". */
    fun lastExport(lastMs: Long, items: Int, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()) =
        "Last export: " + if (lastMs <= 0) "never" else "${date(lastMs, zone, locale)}, $items item${s(items)}"

    fun exportFileName(day: LocalDate) = "${AppInfo.SLUG}-vault-$day.pvault"

    fun exportTitle(o: ExportOutcome) = when (o) {
        is ExportOutcome.Saved -> "Export saved"
        is ExportOutcome.Failed -> "The export did not finish"
        ExportOutcome.Stopped -> "Export stopped"
    }

    fun exportBody(o: ExportOutcome) = when (o) {
        is ExportOutcome.Saved -> "${countAndSize(o.items, o.bytes)}. Keep this file somewhere other than this phone."
        is ExportOutcome.Failed, ExportOutcome.Stopped -> "The Vault is unchanged."
    }

    fun percent(verb: String, fraction: Float) = "$verb ${(fraction.coerceIn(0f, 1f) * 100).toInt()}%"

    /** What the chosen file holds, read without any secret. */
    fun fileInfo(items: Int, bytes: Long, createdMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()) =
        "An export with ${countAndSize(items, bytes)}, made ${date(createdMs, zone, locale)}"

    fun secretLabel(hasPassphrase: Boolean) = if (hasPassphrase) "Recovery code or passphrase" else "Recovery code of the Vault that made it"

    // ---- Settings ----

    const val SETTINGS_TITLE = "Vault settings"
    const val CHANGE_PIN = "Change PIN"
    const val CURRENT_PIN = "Enter your current PIN"
    const val NEW_PIN_AGAIN = "Enter the new PIN again"
    const val PIN_CHANGED = "PIN changed"
    const val LOCK_ROW = "Lock the Vault"
    const val NEW_CODE_ROW = "Make a new recovery code"
    const val NEW_CODE_ROW_BODY = "The old code stops working. Export files made before still open with the old code."
    const val WIPE_ROW = "Erase after wrong PINs"
    const val WIPE_BODY = "When on, that many wrong PINs in a row delete the Vault for good. Off unless you turn it on."
    const val DELETE_VAULT = "Delete Vault"
    const val DELETE_VAULT_ROW_BODY = "Deletes every item in the Vault for good"
    const val DELETE_VAULT_TITLE = "Delete the Vault?"
    const val DELETE_VAULT_BODY = "Every item in the Vault is deleted for good. They are not in Trash. This cannot be undone."
    const val DELETE_PIN = "Enter your PIN to delete the Vault"
    const val NO_BIOMETRIC = "Add a fingerprint or face in the phone's settings first"

    fun wipeLabel(n: Int?) = if (n == null) "Off" else "After $n wrong PINs in a row"

    fun size(bytes: Long): String {
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1000 && i < units.lastIndex) {
            v /= 1000
            i++
        }
        return if (i == 0) "$bytes B" else String.format(Locale.US, if (v < 10) "%.1f %s" else "%.0f %s", v, units[i])
    }

    private fun s(n: Number) = if (n.toLong() == 1L) "" else "s"
    private fun are(n: Int) = if (n == 1) "is" else "are"
    private fun were(n: Int) = if (n == 1) "was" else "were"
}

package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.vault.ExportOutcome
import com.markfoundry.gallery.vault.FileImportResult
import com.markfoundry.gallery.vault.ImportResult
import com.markfoundry.gallery.vault.MoveOutResult
import com.markfoundry.gallery.vault.PinRules
import com.markfoundry.gallery.vault.UnlockResult
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Vault wording from DESIGN 5.28 to 5.33, as plain functions (unit-tested). Shared by the placeholder and designed screens. */
object VaultCopy {
    fun uninstallWarning(appName: String) =
        "If you uninstall $appName or clear its data, the Vault is deleted with it. Export a copy first."

    fun exportWarning(appName: String) =
        "Uninstalling $appName, clearing its data or resetting the phone deletes the Vault. Android does not back it up. An export file is the only copy you control."

    const val SEPARATE_PIN = "This is separate from your phone's PIN."
    const val RECOVERY_INTRO = "If you forget your PIN, this code is the only way to open the Vault. Photos cannot reset it for you."
    const val COPIED = "Copied. Paste it somewhere only you can reach."
    const val LAST_FOUR_MISMATCH = "That does not match the end of the code"
    const val BIOMETRIC_CHANGED = "Fingerprints changed on this phone. Enter your PIN to turn fingerprint unlock back on."
    const val DAMAGED_FILE = "This file is damaged or is not a Vault export"
    const val DAMAGED_ITEM = "This item is damaged and cannot be opened."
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

    fun unlockMessage(r: UnlockResult): String? = when (r) {
        UnlockResult.Opened, UnlockResult.NotSetUp -> null
        is UnlockResult.WrongPin -> if (r.waitMs > 0) "Wrong PIN. ${waitText(r.waitMs)}." else "Wrong PIN"
        is UnlockResult.Wait -> waitText(r.remainingMs)
        UnlockResult.PinUnavailable -> "This phone can no longer check your PIN. Use your recovery code."
        UnlockResult.Wiped -> "Too many wrong PINs. The Vault was deleted."
        is UnlockResult.BadCode -> "That code has a typo. Check each group of 4."
        UnlockResult.WrongCode -> "That recovery code does not open this Vault."
        UnlockResult.BiometricFailed -> "Fingerprint unlock did not work. Enter your PIN."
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

    fun moveOutMessage(r: MoveOutResult): String =
        "Moved ${r.moved} item${s(r.moved)} back to your library" + if (r.failed.isNotEmpty()) ". ${r.failed.size} stayed in the Vault." else ""

    fun deleteTitle(n: Int) = "Delete $n item${s(n)} from the Vault?"
    const val DELETE_BODY = "They are not in Trash. This cannot be undone."

    /** TalkBack label for a grid tile: "Vault item, photo, 24 December 2026". */
    fun tileLabel(isVideo: Boolean, takenMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "Vault item, ${if (isVideo) "video" else "photo"}" + if (takenMs > 0) ", ${date(takenMs, zone, locale)}" else ""

    fun date(ms: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern("d MMMM yyyy", locale).format(Instant.ofEpochMilli(ms).atZone(zone))

    fun lockLabel(seconds: Int): String = when {
        seconds <= 0 -> "Right away"
        seconds < 60 -> "After $seconds seconds"
        else -> (seconds / 60).let { "After $it minute${s(it)}" }
    }

    /** "86 items, 1.2 GB". */
    fun countAndSize(items: Int, bytes: Long) = "$items item${s(items)}, ${size(bytes)}"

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

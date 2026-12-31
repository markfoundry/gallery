package com.markfoundry.gallery.domain

import com.markfoundry.sealedbucket.domain.BackupRun
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words of the backup page and the Utilities card. */
object BackupText {
    private val day = DateTimeFormatter.ofPattern("d MMM yyyy")

    /** "Last backup: 24 Dec 2026, 312 files, 1.4 GB", "..., nothing new", or "No backup yet". */
    fun lastBackup(run: BackupRun?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        if (run == null) return "No backup yet"
        val date = day.withLocale(locale).format(Instant.ofEpochMilli(run.finishedMs).atZone(zone))
        val what = if (run.copied == 0) "nothing new" else "${files(run.copied, locale)}, ${SizeFormat.bytes(run.bytes, locale)}"
        return "Last backup: $date, $what"
    }

    fun files(n: Int, locale: Locale = Locale.getDefault()): String = if (n == 1) "1 file" else "${SizeFormat.count(n, locale)} files"

    /** "214 items to back up", "1 item to back up", or "Everything is backed up". */
    fun notBackedUp(n: Int, locale: Locale = Locale.getDefault()): String = when {
        n <= 0 -> "Everything is backed up"
        n == 1 -> "1 item to back up"
        else -> "${SizeFormat.count(n, locale)} items to back up"
    }
}

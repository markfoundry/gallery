package com.markfoundry.gallery.data.drive

import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.sealedbucket.domain.BackupLayout
import java.util.Locale

/**
 * "Copy to phone" from a drive: where the copies go and what is skipped. Photos land in `Pictures/<folder>/`, a video
 * there or, where the system refuses that, in `Movies/<folder>/`; the folder is named like the drive folder they came
 * from. Nothing on the drive is changed.
 */
object DriveCopy {
    /** A file of this phone's own storage in a folder like "Pictures/Trips/": enough to tell it is a copy already there. */
    data class PhoneFile(val relativePath: String, val name: String, val sizeBytes: Long)

    /** What a copy would do: [toCopy], and how many selected files are on the phone already ([alreadyHere]). */
    data class Plan(val toCopy: List<DriveEntry>, val alreadyHere: Int) {
        val bytes: Long get() = toCopy.sumOf { it.sizeBytes.coerceAtLeast(0) }
    }

    /** "Pictures/Goa trip/" for [top] "Pictures" and a drive folder called "Goa trip". */
    fun phoneFolder(top: String, name: String): String = "$top/${BackupLayout.safeSegment(name)}/"

    /** The folders to try, in order, for [entry]. */
    fun foldersFor(entry: DriveEntry, name: String): List<String> =
        if (entry.isVideo) listOf(phoneFolder("Pictures", name), phoneFolder("Movies", name)) else listOf(phoneFolder("Pictures", name))

    fun mimeOf(entry: DriveEntry): String = FormatSupport.mimeOf(entry.mime, entry.name)

    /** The two folders a copy of [folderName] can land in: where to look for what is there already. */
    fun existingFolders(folderName: String): List<String> = listOf(phoneFolder("Pictures", folderName), phoneFolder("Movies", folderName))

    /** [path] as a LIKE pattern that matches only itself: `%`, `_` and the escape character are made plain (ESCAPE '\\'). */
    fun likeEscaped(path: String): String = path.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /**
     * Photos and videos of [selected] that are not on the phone yet (same name and size in the destination folder).
     * [onPhone] is what this phone's own storage holds in [existingFolders]: a card's folder of the same name is not a copy
     * on the phone.
     */
    fun plan(selected: List<DriveEntry>, folderName: String, onPhone: List<PhoneFile>): Plan {
        val folders = existingFolders(folderName).map(::norm).toSet()
        val have = HashSet<String>()
        for (m in onPhone) if (norm(m.relativePath) in folders) have += key(m.name, m.sizeBytes)
        val toCopy = ArrayList<DriveEntry>()
        var already = 0
        for (e in selected) {
            if (!e.isMedia) continue
            if (key(e.name, e.sizeBytes) in have) already++ else toCopy += e
        }
        return Plan(toCopy, already)
    }

    private fun key(name: String, size: Long) = "${name.lowercase(Locale.ROOT)}|$size"

    private fun norm(path: String) = path.trim().trimEnd('/').lowercase(Locale.ROOT)

    /** One line for the snackbar after a copy; [stopped]: the user pressed Cancel. */
    fun summary(copied: Int, skipped: Int, failed: Int, folder: String, stopped: Boolean = false): String {
        val where = folder.trimEnd('/')
        fun files(n: Int) = if (n == 1) "1 file" else "${SizeFormat.count(n)} files"
        val base = when {
            copied == 0 && failed == 0 && skipped == 0 -> if (stopped) "" else "Nothing to copy"
            copied == 0 && failed == 0 -> if (skipped == 1) "Nothing to copy: it was already on this phone" else "Nothing to copy: all $skipped were already on this phone"
            copied == 0 && skipped == 0 -> "Could not copy ${files(failed)}"
            else -> buildString {
                append("Copied ${files(copied)} to $where")
                if (skipped > 0) append(if (skipped == 1) ", 1 was already there" else ", $skipped were already there")
                if (failed > 0) append(if (failed == 1) ", 1 could not be copied" else ", $failed could not be copied")
            }
        }
        return if (stopped) "Stopped. $base".trim() else base
    }
}

package com.markfoundry.gallery.data.drive

import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.sealedbucket.domain.BackupLayout
import com.markfoundry.sealedbucket.domain.BackupRecord
import java.util.Locale

/**
 * Which folder of this phone each copy in a drive's "Photos backup" came from, so a folder the user blurred
 * (docs/PRIVATE-BLUR.md) stays blurred where its copies are. A copy sits under the date ("2026/12/IMG_1.jpg") or under the
 * phone's own folders ("Pictures/Private/IMG_1.jpg"); the path says nothing in the first case, so the backup's ledger
 * does: it keeps where each copy went and the key of the file it came from. Pure Kotlin.
 *
 * @param sourceFolder a copy's path inside "Photos backup" (lower case) to the folder key it came from, from the ledger.
 * @param selected the folders the backup takes, for a copy the ledger does not know.
 */
class BackupCopies(
    private val sourceFolder: Map<String, String> = emptyMap(),
    private val selected: Set<String> = emptySet(),
) {
    /**
     * The folder key the blur rule is asked about for [docId] on [tree]: its own folder's, unless it is a copy in a
     * "Photos backup" folder. A copy the ledger knows is its source's folder. One it does not (made by another phone, or the
     * list is gone) follows its path when that is a mirror of the phone ("Pictures/Private/" is blurred), else the folders
     * the backup takes: if any of them is blurred the copy is, since there is no telling which one it came from.
     */
    fun folderKeyOf(tree: String, docId: String, folders: PrivateFolders): String {
        val own = TreeIds.folderKeyOf(tree, docId)
        val inside = pathInBackup(tree, docId) ?: return own
        sourceFolder[inside.lowercase(Locale.ROOT)]?.let { return it }
        val mirrored = inside.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        if (folders.isMarked(mirrored)) return mirrored
        return selected.firstOrNull { folders.isMarked(it) } ?: mirrored
    }

    companion object {
        private val backupFolder = Regex("""${Regex.escape(BackupLayout.FOLDER)}( \(\d+\))?""", RegexOption.IGNORE_CASE)
        private val sharedSuffix = Regex("""#\d+$""")

        /** The ledger's rows of the backup destination as a lookup, [selected] being the folders the backup takes. */
        fun of(records: Collection<BackupRecord>, selected: Set<String>): BackupCopies =
            BackupCopies(records.associate { it.destPath.lowercase(Locale.ROOT) to folderOf(it.key) }, selected)

        /** "DCIM/Camera/" of the key "DCIM/Camera/IMG_1.jpg" (or "DCIM/Camera/IMG_1.jpg#7" when two volumes had that name). */
        internal fun folderOf(key: String): String {
            val folder = sharedSuffix.replace(key, "").substringBeforeLast('/', "")
            return if (folder.isEmpty()) "" else "$folder/"
        }

        /** The path of the file inside the backup's folder ("2026/12/IMG_1.jpg"), or null when it is not in one. */
        internal fun pathInBackup(tree: String, docId: String): String? {
            if (TreeIds.authority(tree) != TreeIds.EXTERNAL_STORAGE) return null
            val parts = TreeIds.pathOf(docId).split('/').filter { it.isNotEmpty() }
            val at = parts.indexOfFirst { backupFolder.matches(it) }
            return if (at < 0 || at == parts.lastIndex) null else parts.drop(at + 1).joinToString("/")
        }
    }
}

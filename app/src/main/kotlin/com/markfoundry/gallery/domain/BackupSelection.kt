package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.Locale

/** Which library items a backup takes. Pure Kotlin. */
object BackupSelection {
    /** The Camera folder: what a backup takes until the user picks others. */
    val DEFAULT_ALBUMS: Set<String> = setOf("DCIM/Camera/")

    /** A folder key compared without case or the last slash ("DCIM/Camera/" is "dcim/camera"). */
    fun normal(album: String): String = album.trim().trimEnd('/').lowercase(Locale.ROOT)

    /**
     * The files in [albums] (folders, by relative path), newest first as [items] is. Never taken, even from a chosen
     * folder: anything in the Trash (a trashed item carries its expiry) and files that are not in the library at all (a
     * negative id: something another app handed over). The Vault's own files are not in the library, so they never get
     * here; the originals of an import that is not finished are, which is why a run waits for it (`BackupPreflight`).
     * [insideFolder] is the backup's own folder when it is on this phone: what is in it is a copy already, and is never
     * backed up again.
     */
    fun sources(items: List<MediaItem>, albums: Set<String>, insideFolder: String? = null): List<BackupSource> {
        if (albums.isEmpty()) return emptyList()
        val chosen = albums.mapTo(HashSet(), ::normal)
        val out = ArrayList<BackupSource>()
        for (item in items) {
            if (!canBackUp(item, insideFolder)) continue
            if (normal(Albums.keyOf(item)) !in chosen) continue
            out += sourceOf(item)
        }
        return withOwnKeys(out)
    }

    /**
     * Exactly the files with these library [ids] ("Back up" of a selection), whatever folders are chosen, in the order of [items]. The same files are
     * never taken as in [sources] (the Trash, a file that is not in the library, the backup's own folder), and each gets the key an album run gives
     * it: a folder and a name that two files of the library share is "key#id" here too, so both kinds of run read and write one ledger row per file.
     */
    fun explicit(items: List<MediaItem>, ids: Set<Long>, insideFolder: String? = null): List<BackupSource> {
        if (ids.isEmpty()) return emptyList()
        val picked = ArrayList<BackupSource>()
        for (item in items) if (item.id in ids && canBackUp(item, insideFolder)) picked += sourceOf(item)
        if (picked.isEmpty()) return picked
        // How many files of the whole library have each picked key: a twin that was not picked still makes the key a shared one.
        val wanted = picked.mapTo(HashSet()) { it.key }
        val counts = HashMap<String, Int>()
        for (item in items) {
            val key = item.relativePath + item.name
            if (key in wanted && canBackUp(item, insideFolder)) counts.merge(key, 1, Int::plus)
        }
        return picked.map { if ((counts[it.key] ?: 0) > 1) it.copy(key = "${it.key}#${it.mediaId}") else it }
    }

    /** Whether a backup may take [item] at all: in the library, not in the Trash, and not a copy in the backup's own folder. */
    fun canBackUp(item: MediaItem, insideFolder: String? = null): Boolean =
        item.id >= 0 && item.source == null && item.expiresSec <= 0 && !(insideFolder != null && isInside(item.relativePath, insideFolder))

    private fun sourceOf(item: MediaItem) = BackupSource(
        key = item.relativePath + item.name,
        name = item.name,
        relativePath = item.relativePath,
        sizeBytes = item.sizeBytes,
        modifiedMs = item.modifiedSec * 1000,
        dateMs = dateOf(item),
        mediaId = item.id,
        mime = item.mime,
        untyped = item.untyped,
        width = item.width,
        height = item.height,
    )

    /**
     * The library merges the phone and its memory cards, and a folder and a name can exist on both: one key would give
     * both files one ledger row, which then describes whichever was copied last, so every run copies the other again.
     * A key two files share becomes "key#id" for both (the library id is the same on every run); a key that is alone
     * stays as it is, so rows written before keep their meaning.
     */
    private fun withOwnKeys(sources: List<BackupSource>): List<BackupSource> {
        val seen = HashSet<String>()
        val shared = HashSet<String>()
        for (s in sources) if (!seen.add(s.key)) shared += s.key
        if (shared.isEmpty()) return sources
        return sources.map { if (it.key in shared) it.copy(key = "${it.key}#${it.mediaId}") else it }
    }

    /**
     * True when [relativePath] is [folder] or below it (a whole folder name at a time: "BackupTestimony/" is not inside
     * "BackupTest"), without case. An empty [folder] contains nothing: a backup folder on this phone is never skipped by mistake.
     */
    fun isInside(relativePath: String, folder: String): Boolean {
        val f = normal(folder)
        if (f.isEmpty()) return false
        val p = normal(relativePath)
        return p == f || p.startsWith("$f/")
    }

    private fun dateOf(item: MediaItem): Long = when {
        item.takenMs > 0 -> item.takenMs
        item.modifiedSec > 0 -> item.modifiedSec * 1000
        item.addedSec > 0 -> item.addedSec * 1000
        else -> 0L
    }
}

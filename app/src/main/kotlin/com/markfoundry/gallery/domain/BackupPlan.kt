package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One file the ledger knows is at the destination: what it was on this phone ([sizeBytes], [modifiedMs]) when it was
 * copied, and where it went ([destPath], relative to the destination, for example `2026/12/IMG_1.jpg`).
 */
data class BackupRecord(val key: String, val sizeBytes: Long, val modifiedMs: Long, val destPath: String, val atMs: Long)

/**
 * A file a run could not copy and will not try again until it changes: the drive refuses it for its size ([TOO_BIG],
 * a file over 4 GiB on FAT32). Kept with the size and modified time it had, so an edited file is looked at again.
 */
data class BackupSkip(val key: String, val sizeBytes: Long, val modifiedMs: Long, val reason: String, val atMs: Long) {
    companion object {
        const val TOO_BIG = "too_big"
    }
}

/**
 * The SHA-256 (64 lower-case hex) of a file's bytes as they were read when it had [sizeBytes] and [modifiedMs]: a bucket's run looks
 * for a copy already there by it (docs/DEDUP.md). Good only while the file still has that size and time.
 */
data class BackupHash(val key: String, val sizeBytes: Long, val modifiedMs: Long, val sha256: String)

/** How the last backup run ended: [complete] is false when it was stopped, or the drive went away part way. */
data class BackupRun(val finishedMs: Long, val copied: Int, val bytes: Long, val failed: Int, val complete: Boolean)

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
            if (item.id < 0 || item.source != null || item.expiresSec > 0) continue
            if (insideFolder != null && isInside(item.relativePath, insideFolder)) continue
            if (normal(Albums.keyOf(item)) !in chosen) continue
            out += BackupSource(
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
        }
        return withOwnKeys(out)
    }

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

/** What a run still has to copy, from the ledger alone (no look at the destination). */
data class BackupPlan(val pending: List<BackupSource>, val done: Int, val skipped: Int = 0, val missing: Int = 0) {
    val pendingBytes: Long get() = pending.sumOf { it.sizeBytes }
}

object BackupPlanner {
    /**
     * A source is done when the ledger has its key with the same size and modified time and [isOnDrive] still finds
     * the copy (a copy that was deleted, or cut short, is pending again); a file changed since is pending again too (it
     * is copied next to the old one, never over it). A file in [skipped] with the same size and time is left out: the
     * drive refused it and nothing about it changed. Pending files come newest first, so the photos taken last are
     * the first to be safe.
     */
    fun plan(
        sources: List<BackupSource>,
        ledger: Map<String, BackupRecord>,
        skipped: Map<String, BackupSkip> = emptyMap(),
        isOnDrive: (BackupRecord) -> Boolean = { true },
    ): BackupPlan {
        var done = 0
        var left = 0
        var missing = 0
        val pending = ArrayList<BackupSource>()
        for (s in sources) {
            val r = ledger[s.key]
            val skip = skipped[s.key]
            when {
                r != null && r.sizeBytes == s.sizeBytes && r.modifiedMs == s.modifiedMs ->
                    if (isOnDrive(r)) {
                        done++
                    } else {
                        missing++
                        pending += s
                    }
                skip != null && skip.sizeBytes == s.sizeBytes && skip.modifiedMs == s.modifiedMs -> left++
                else -> pending += s
            }
        }
        pending.sortByDescending { it.dateMs }
        return BackupPlan(pending, done, left, missing)
    }
}

/** The free-space check before a run starts. */
sealed interface BackupSpace {
    data object Ok : BackupSpace
    data class Refused(val needed: Long, val free: Long) : BackupSpace

    companion object {
        /** A drive keeps a little for itself (file tables, its own housekeeping): a run must leave this much free. */
        const val RESERVE_BYTES = 32L * 1024 * 1024

        /** [free] null: the drive does not say, and the run goes on (a full drive then stops it file by file). */
        fun check(needed: Long, free: Long?): BackupSpace = when {
            needed <= 0 || free == null -> Ok
            needed + RESERVE_BYTES > free -> Refused(needed, free)
            else -> Ok
        }
    }
}

/** The words of the backup page and the Library card. */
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

    /** "Not backed up yet: 214", or "Everything is backed up". */
    fun notBackedUp(n: Int, locale: Locale = Locale.getDefault()): String =
        if (n <= 0) "Everything is backed up" else "Not backed up yet: ${SizeFormat.count(n, locale)}"
}

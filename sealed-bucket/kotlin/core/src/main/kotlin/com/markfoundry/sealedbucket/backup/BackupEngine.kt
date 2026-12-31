package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.backup.cloud.CloudFailure
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupLayout
import com.markfoundry.sealedbucket.domain.BackupPlan
import com.markfoundry.sealedbucket.domain.BackupPlanner
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import com.markfoundry.sealedbucket.domain.BackupSkip
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.domain.BackupSpace
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * How far a run has got: files and bytes, and the name of the file it is on. [bytesSkipped]: the part of [bytesDone] that is files the
 * destination already held (nothing was sent for them): the bar counts them, a count of what went over the network leaves them out.
 */
data class BackupProgress(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long, val current: String, val bytesSkipped: Long = 0)

/**
 * What the caller can do to a run: [stop] is asked between chunks of a file, [progress] is told as it goes, and [hold]
 * (asked as often as [stop]) ends the run when something else needs the photos left alone (on the phone, an unfinished Vault import).
 * [between] is asked after every file but the last (docs/EFFICIENCY.md: it sleeps to the CPU budget and says false when the phone
 * is to be left alone or the run was stopped): false ends the run at that file boundary as [BackupEnd.Stopped], with every file
 * so far in the ledger and none counted as failed, or as [BackupEnd.Held] when it was the hold that stopped it.
 * [pausedFor] says why the last [between] said false when nobody stopped the run (on the phone, the pacer's reason). With uploads at once
 * (docs/CLOUD_BACKUP.md 13.11) the files in flight finish first when it is [PauseKind.LET_UPLOADS_FINISH]; any other pause, a stop or the
 * hold ends them. [uploadsAllowed] says how many may be in flight now. The host narrows it while the phone asks for fewer uploads (on the phone:
 * swap nearly full, nothing short): at once, at any time; files in flight above it finish, and none starts until fewer run. It is **raised** only where
 * the pacer was asked: at the start of the run, and right after a file's end for which [between] said to go on, so a rise starts a file only after a
 * pause check, except a twin's give-back (a file that waited for the twin with its hash goes again: its slot comes free with no file end and no check). The
 * approval at the start is the host's deferral check, taken before the library was read, not a check at the moment of the first start. It never raises
 * the target's own count, and under one is one.
 */
class BackupControl(
    val stop: () -> Boolean = { false },
    val progress: (BackupProgress) -> Unit = {},
    val hold: () -> Boolean = { false },
    val between: () -> Boolean = { true },
    val pausedFor: () -> PauseKind? = { null },
    /** What the run says in the log besides its progress (the plan, a heartbeat, a file that took long, a pause); nothing by default. */
    val notes: BackupRunNotes = BackupRunNotes.None,
    val uploadsAllowed: () -> Int = { UploadSlots.MAX },
    /**
     * Asked before a file starts, while one waits (about once a second, not only at a file's end): the host's answer to a pause that must not wait for a
     * file to end (on the phone: memory has run short), as [pausedFor] answers one found at a file's end, or null for none. Treated as a false [between]:
     * the same [PauseKind] decides whether the uploads in flight end or finish, and no file starts. Must be quick and must not sleep.
     */
    val urgentPause: () -> PauseKind? = { null },
    /**
     * Of [uploadsAllowed], how many may be files of [UploadSlots.SMALL_BELOW] or more. A host whose run can be cut short (on the phone: a run
     * in the background, which Android ends after ten minutes) says one, so that long uploads do not share the line and all miss the cut,
     * or **zero for big files alone**: every small file first, then one big file at a time with nothing beside it ([UploadSlots.take]).
     */
    val bigUploadsAllowed: () -> Int = { UploadSlots.MAX },
    /**
     * Told once, before the first file is sent, how many bytes the destination fetched to read its list of what was deleted ([Deletions.fetchedBytes]),
     * when that is more than none: [progress] counts only what is sent, and a host that counts a link's data counts these too.
     */
    val listRead: (Long) -> Unit = {},
)

/** Why a run ended. */
sealed interface BackupEnd {
    /** It went through every file (some may have failed: see [BackupResult.failed]). */
    data object Complete : BackupEnd

    /** The user (or the system) stopped it. What was copied stays; the next run goes on. */
    data object Stopped : BackupEnd

    /** The drive has too little room: nothing was copied. */
    data class Refused(val needed: Long, val free: Long) : BackupEnd

    /** The drive filled up part way. */
    data object DriveFull : BackupEnd

    /** The drive went away (unplugged, the card is out, the provider is not answering). */
    data object Unavailable : BackupEnd

    /** The system no longer lets Photos write to the destination (the grant was taken back). Checked before a run starts. */
    data object NoAccess : BackupEnd

    /** The host's hold ended it ([BackupControl.hold]). On the phone: adding photos to the Vault is not finished, and a copy would not be protected. */
    data object Held : BackupEnd

    /** This phone has no room to keep the backup's list of what is copied. */
    data object PhoneFull : BackupEnd

    /** The drive takes no writes at all (a write-protected card). */
    data object ReadOnly : BackupEnd

    /** The photos cannot be read: the permission is off, or the library did not answer. */
    data object NoLibraryAccess : BackupEnd

    /** A cloud destination cannot be used, or is full ([why]); see [com.markfoundry.sealedbucket.backup.cloud.CloudWhy]. */
    data class Cloud(val why: com.markfoundry.sealedbucket.backup.cloud.CloudWhy) : BackupEnd
}

data class BackupResult(
    val end: BackupEnd,
    val copied: Int,
    /** Files that were at the destination already (a lost ledger, or a kill before the ledger was written). */
    val alreadyThere: Int,
    val failed: Int,
    val bytes: Long,
    /** Files not looked at when the run ended early. */
    val remaining: Int,
    /** Files the drive refuses for their size (over 4 GiB on FAT32): left alone until they change. */
    val skipped: Int = 0,
    /** Files a bucket's index lists that the bucket no longer holds, not put right by this run: a loss. */
    val lost: Int = 0,
    /** Index segments of a bucket that cannot be read, or whose numbers no segment carries: the list of what is in the bucket is incomplete (the files are not necessarily gone). */
    val damaged: Int = 0,
    /** Files a bucket held the bytes of already, recorded as held by that object and not uploaded (spec/DEDUP.md), and their size. */
    val duplicates: Int = 0,
    val duplicateBytes: Long = 0,
    /** Files left out because their copy was deleted from the backup on purpose (spec/CLOUD_DELETE.md section 5.4). */
    val removed: Int = 0,
)

/**
 * "Back up now": copies the files [BackupPlanner] says are new to a [BackupTarget], one at a time to a drive and several at once
 * to a bucket ([KeyedUploads]), and writes each into the [ledger] only once it is verified at the destination.
 *
 * - **Never overwrites**: a name that is taken (by a different file) becomes "name (1).ext".
 * - **Never deletes from the phone**: [SourceReader] only opens. The only thing ever removed is a leftover partial file
 *   of its own, which has the [BackupLayout.TEMP_SUFFIX].
 * - **Verifies**: a file is written under a temporary name; its size at the destination must equal the bytes read
 *   and the size the library said, and read back from the drive it must give the same CRC32 as the bytes written, or
 *   it is thrown away and tried once more, then counted as failed.
 * - **Checks the ledger against the drive**: a file the ledger calls done is looked for in its folder (one listing
 *   per folder); a copy that is gone or cut short is copied again.
 * - **Resumable**: every file is recorded on its own, so a run that dies (a kill, the drive pulled) loses at most the
 *   file it was on. A file moved into place just before a kill is found at the destination next time and recorded
 *   without a second copy.
 * - **Free space first**: what still has to be copied is counted, and a drive with less room than that (and a small
 *   reserve) refuses the run before it starts.
 *
 * Blocking: run it off the main thread.
 */
class BackupEngine(
    private val target: BackupTarget,
    private val ledger: BackupLedger,
    private val reader: SourceReader,
    private val arrangement: BackupArrangement,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The one buffer every read and copy to a drive goes through: a drive run does one thing at a time (each upload to a bucket has its own). */
    private val buffer = ByteArray(CHUNK)

    private class Dir(val folders: List<String>) {
        val entries = HashMap<String, TargetEntry>()

        fun key(name: String) = name.lowercase(Locale.ROOT)

        fun taken(name: String) = key(name) in entries
    }

    /**
     * One file of the run: where it goes. [name] is the free name it will be copied under; a [check] job instead finds a
     * file of the same name and size at the destination with no ledger row, which is it only if the bytes agree.
     */
    private class Job(val source: BackupSource, val dir: Dir, var name: String, var check: Boolean, val candidates: List<TargetEntry> = emptyList())

    /** What reading a file and the drive's file of the same name showed. */
    private enum class Compared { Same, Different, Interrupted }

    /** A bucket: files by id, no folders or names to claim, and a ledger that is believed (see [KeyedTarget]). Null for a drive. */
    private val keyed: KeyedTarget? = target as? KeyedTarget

    fun run(sources: List<BackupSource>, control: BackupControl = BackupControl()): BackupResult {
        val t = Tally()
        var jobs: List<Job> = emptyList()
        // A file this size or more failed for its size: the same goes for every bigger one, so none is copied to find out.
        var tooBigFrom = Long.MAX_VALUE
        var leftOut = 0

        fun result(end: BackupEnd): BackupResult {
            val remaining = (jobs.size - t.copied - t.already - t.failed - t.skipped - t.duplicates).coerceAtLeast(0)
            if (t.copied > 0 || end == BackupEnd.Complete) {
                try {
                    ledger.setLastRun(target.id, BackupRun(now(), t.copied, t.bytes, t.failed, complete = end == BackupEnd.Complete))
                } catch (e: LedgerFull) {
                    // The run's own ending is what counts; the line "Last backup" waits for room.
                }
            }
            return BackupResult(end, t.copied, t.already, t.failed, t.bytes, remaining, t.skipped, keyed?.lostCount() ?: 0, keyed?.damagedCount() ?: 0, t.duplicates, t.duplicateBytes, leftOut)
        }

        try {
            if (control.hold()) return result(BackupEnd.Held)
            if (control.stop()) return result(BackupEnd.Stopped)
            if (!ledger.hasRoom()) return result(BackupEnd.PhoneFull)
            var records = ledger.records(target.id)
            // Without a second look at the destination: what the ledger and the target already know decides.
            fun plan(): BackupPlan = BackupPlanner.plan(
                sources, records, ledger.skipped(target.id), if (keyed != null) keyed::isThere else DrivePresence(target)::isThere, ledger.removed(target.id),
            ).also { leftOut = it.removed }
            // A bucket is believed, not listed (a request per file to look for the copy would cost more than the copy), except for what
            // it found missing when it checked its own index against its objects, a few days apart.
            fun planJobs(): List<Job> {
                keyed?.prepare(records.size)
                val plan = plan()
                return if (keyed != null) plan.pending.map { Job(it, Dir(emptyList()), it.name, check = false) } else resolve(plan.pending, records)
            }
            jobs = planJobs()
            // Listing the drive's folders can take long: a stop asked meanwhile ends the run before anything is written.
            if (control.hold()) return result(BackupEnd.Held)
            if (control.stop()) return result(BackupEnd.Stopped)
            var toCopy = jobs.filterNot { it.check }
            var preflighted = toCopy.isNotEmpty()
            if (preflighted) {
                target.preflight()
                // A destination that found itself wiped (a bucket without its key object) was planned from rows that are not true: asked again, planned again.
                if (keyed?.needsReplan() == true) {
                    jobs = planJobs()
                    toCopy = jobs.filterNot { it.check }
                }
                // A bucket's list is read before anything is sent: what was deleted from the backup, here or on another device, is settled in the
                // ledger and left out of this run (spec/CLOUD_DELETE.md sections 3.6, 5.3 and 5.4).
                if (keyed != null && toCopy.isNotEmpty() && settleDeletions(keyed, records, toCopy.map { it.source }, control.listRead)) {
                    records = ledger.records(target.id)
                    jobs = plan().pending.map { Job(it, Dir(emptyList()), it.name, check = false) }
                    toCopy = jobs
                }
                keyed?.planned(toCopy.size, records.size)
            }
            val needed = toCopy.sumOf { it.source.sizeBytes }
            control.notes.planned(toCopy.size, needed, keyed?.uploadsAtOnce?.coerceIn(1, UploadSlots.MAX) ?: 1)
            val space = BackupSpace.check(needed, if (toCopy.isEmpty()) null else target.freeBytes())
            if (space is BackupSpace.Refused) return BackupResult(BackupEnd.Refused(space.needed, space.free), 0, 0, 0, 0, jobs.size)
            // What the plainly new files that are not written yet still need; a file that was taken for a copy already there
            // and turns out to be another picture needs room too, which the first check could not count.
            var stillNeeded = needed

            // A file skipped as a duplicate moves the bar as far as one copied.
            fun report(current: String, partial: Long = 0) {
                control.progress(BackupProgress(t.done, jobs.size, t.bytes + t.duplicateBytes + partial, needed, current, t.duplicateBytes))
                // A drive copies one file at a time; a bucket's uploads say it from their own loop (KeyedUploads).
                if (keyed == null) control.notes.heartbeat(t.done, jobs.size, t.bytes + partial, 1)
            }

            fun leaveAlone(s: BackupSource) {
                ledger.skip(target.id, BackupSkip(s.key, s.sizeBytes, s.modifiedMs, BackupSkip.TOO_BIG, now()))
                t.skipped++
            }

            if (keyed != null) {
                // A bucket: several files at once, each recorded by this thread once it is in the bucket (docs/CLOUD_BACKUP.md 13.11), and a file
                // whose bytes it holds already recorded as held by that object, with nothing uploaded (13.14).
                val hasher = if (toCopy.isNotEmpty() && keyed.readContents()) ContentHasher(reader) else null
                val uploads = KeyedUploads(
                    keyed, control, t, ::report,
                    copy = { s, shared, buf, partial -> copyFile(Job(s, Dir(emptyList()), s.name, check = false), shared, buf, partial) },
                    // The row keeps what this run's own upload stored (its hash and the bucket's tag), when the bucket vouched for it.
                    record = { s ->
                        val stored = keyed.storedAs(s)
                        ledger.record(target.id, BackupRecord(s.key, s.sizeBytes, s.modifiedMs, keyed.pathFor(s), now(), stored?.sha256, stored?.tag))
                    },
                    leaveAlone = ::leaveAlone,
                    chunk = CHUNK,
                    hasher = hasher,
                    recordDuplicate = { s, path -> ledger.record(target.id, BackupRecord(s.key, s.sizeBytes, s.modifiedMs, path, now())) },
                )
                return result(uploads.run(jobs.map { it.source }))
            }

            // Asked after a file, unless it was the last one (nothing is left to wait for, and a stop there would only repeat the run).
            fun goOn(index: Int): BackupEnd? {
                if (index >= jobs.lastIndex || control.between()) return null
                val held = control.hold()
                control.notes.paused(control.pausedFor(), held)
                return if (held) BackupEnd.Held else BackupEnd.Stopped
            }

            for ((index, job) in jobs.withIndex()) {
                if (control.hold()) return result(BackupEnd.Held)
                if (control.stop()) return result(BackupEnd.Stopped)
                val s = job.source
                val plain = !job.check
                if (job.check) {
                    when (compare(job, control)) {
                        Compared.Same -> {
                            ledger.record(target.id, record(job, job.name))
                            t.already++
                            t.done++
                            report(s.name)
                            // Reading both copies is input and output too: paced like a copy.
                            goOn(index)?.let { return result(it) }
                            continue
                        }
                        Compared.Interrupted -> return result(if (control.hold()) BackupEnd.Held else BackupEnd.Stopped)
                        Compared.Different -> {
                            if (!preflighted) {
                                target.preflight()
                                preflighted = true
                            }
                            if (BackupSpace.check(s.sizeBytes + stillNeeded, target.freeBytes()) is BackupSpace.Refused) return result(BackupEnd.DriveFull)
                            giveFreeName(job)
                        }
                    }
                }
                if (s.sizeBytes >= tooBigFrom) {
                    leaveAlone(s)
                } else {
                    when (val a = copyFile(job, control, buffer) { partial -> report(s.name, partial) }) {
                        is Attempt.Copied -> {
                            ledger.record(target.id, record(job, job.name))
                            t.copied++
                            t.bytes += a.bytes
                        }
                        Attempt.Failed -> t.failed++
                        Attempt.TooBig -> {
                            tooBigFrom = minOf(tooBigFrom, s.sizeBytes)
                            leaveAlone(s)
                        }
                        Attempt.Stopped -> return result(BackupEnd.Stopped)
                        Attempt.Held -> return result(BackupEnd.Held)
                    }
                }
                if (plain) stillNeeded -= s.sizeBytes
                t.done++
                report(s.name)
                // A file is the unit of work: a pause or a stop ends the run here, the ledger already holds every file so far.
                goOn(index)?.let { return result(it) }
            }
            return result(BackupEnd.Complete)
        } catch (e: TargetUnavailable) {
            return result((e as? CloudFailure)?.let { BackupEnd.Cloud(it.why) } ?: BackupEnd.Unavailable)
        } catch (e: TargetFull) {
            return result((e as? CloudFailure)?.let { BackupEnd.Cloud(it.why) } ?: BackupEnd.DriveFull)
        } catch (e: java.io.InterruptedIOException) {
            // A bucket asked to stop while it was looking at itself (before the first file): nothing is half written.
            return result(if (control.hold()) BackupEnd.Held else BackupEnd.Stopped)
        } catch (e: TargetReadOnly) {
            return result(BackupEnd.ReadOnly)
        } catch (e: LedgerFull) {
            return result(BackupEnd.PhoneFull)
        } finally {
            // However the run ended, a target that holds something back (a bucket's index) puts it down.
            keyed?.finishRun()
            // A file this run sent whose id another device deleted meanwhile: its entry was left out, and its row says so now, not at some later run.
            try {
                keyed?.deletedMeanwhile()?.forEach { (place, at) -> ledger.markRemoved(target.id, place, at) }
            } catch (_: LedgerFull) {
                // The next run's read of the list settles it.
            }
        }
    }

    /**
     * Sets the ledger beside what [keyed]'s list says was deleted from the backup; true when a row changed, so the plan is made again.
     * - A copied row whose object is deleted moves to the removed rows, with every file recorded as held by that object.
     * - A removed row whose object is live again with an entry later than the row's tombstone (put back on another device) is a copied row again.
     * - A file about to be sent whose own object is deleted (no row: a lost ledger, a new phone with the same file) gets a removed row instead of an
     *   upload. An edited or moved file has another id, so it is not one of these and is sent.
     */
    private fun settleDeletions(keyed: KeyedTarget, records: Map<String, BackupRecord>, pending: List<BackupSource>, listRead: (Long) -> Unit): Boolean {
        val removed = ledger.removed(target.id)
        val d = keyed.deletions(removed.values.mapTo(HashSet()) { it.destPath }) ?: return false
        if (d.fetchedBytes > 0) listRead(d.fetchedBytes)
        var changed = false
        for (place in records.values.mapTo(LinkedHashSet()) { it.destPath }) {
            val at = d.removedAt[place] ?: continue
            if (ledger.markRemoved(target.id, place, at) > 0) changed = true
        }
        for (row in removed.values.distinctBy { it.destPath }) {
            val live = d.liveAt[row.destPath] ?: continue
            if (row.destPath !in d.removedAt && live > row.atMs && ledger.unremove(target.id, row.destPath) > 0) changed = true
        }
        val again = LinkedHashSet<String>()
        for (s in pending) {
            val place = keyed.pathFor(s)
            val row = removed[s.key]
            // "Back up again" of exactly this file is the one way past: it is sent as a new copy even when its old object is still there.
            if (row != null && row.again && row.sizeBytes == s.sizeBytes && row.modifiedMs == s.modifiedMs) {
                again += place
                continue
            }
            val at = d.removedAt[place] ?: continue
            ledger.recordRemoved(target.id, BackupRemoved(s.key, s.sizeBytes, s.modifiedMs, place, at))
            changed = true
        }
        if (again.isNotEmpty()) keyed.backUpAgain(again)
        return changed
    }

    /** Where every pending file goes, reading each destination folder once. Names are claimed so two files never get one. */
    private fun resolve(pending: List<BackupSource>, records: Map<String, BackupRecord>): List<Job> {
        val dirs = HashMap<String, Dir>()
        val jobs = ArrayList<Job>(pending.size)
        for (s in pending) {
            val folders = BackupLayout.folders(arrangement, s, zone)
            val dir = dirs.getOrPut(folders.joinToString("/").lowercase(Locale.ROOT)) { load(folders) }
            val wanted = BackupLayout.fileName(s.name)
            val existing = dir.entries[dir.key(wanted)]
            // Only a file the ledger knows nothing about can be one already copied, and only if the bytes agree (see
            // [compare]). One it has a record for was edited since (a rotation or a date fix can keep the size, and the
            // drive keeps no modified time): it is copied again.
            val candidates = if (existing != null && !existing.isDir && records[s.key] == null) checkCandidates(dir, wanted, existing, s) else emptyList()
            if (candidates.isNotEmpty()) {
                jobs += Job(s, dir, candidates.first().name, check = true, candidates)
            } else {
                jobs += Job(s, dir, claim(dir, wanted, s), check = false)
            }
        }
        return jobs
    }

    /**
     * The files at the destination that [s] may already be: the one of its name, and its numbered neighbours ("name (1).ext"
     * ...) of the same size. Two files that share a name on this phone and a card get a name and a numbered one; when one of
     * them goes (a card taken out, a rescan that gives new ids) the other has a key no row knows, and its copy may be the
     * numbered one. The bytes decide, in [compare].
     */
    private fun checkCandidates(dir: Dir, wanted: String, existing: TargetEntry, s: BackupSource): List<TargetEntry> {
        val out = ArrayList<TargetEntry>(2)
        if (sameFile(existing, s)) out += existing
        for (n in 1..NEIGHBOURS) {
            val neighbour = dir.entries[dir.key(BackupLayout.numbered(wanted, n))] ?: break
            if (!neighbour.isDir && sameFile(neighbour, s)) out += neighbour
        }
        return out
    }

    /** The first free name for [wanted] in [dir], taken for [s] so no other file of the run gets it. */
    private fun claim(dir: Dir, wanted: String, s: BackupSource): String {
        val name = BackupLayout.freeName(wanted) { dir.taken(it) }
        dir.entries[dir.key(name)] = TargetEntry(name, s.sizeBytes, s.modifiedMs, false)
        return name
    }

    private fun giveFreeName(job: Job) {
        job.name = claim(job.dir, BackupLayout.fileName(job.source.name), job.source)
        job.check = false
    }

    /**
     * Reads the phone's file once and each drive file it may be (see [checkCandidates]) and compares their checksums. The
     * first that agrees is the copy ([Job.name] is then its name). Anything short of a certain match ends as
     * [Compared.Different], and the phone's file is copied under a free name: a copy is never skipped on a doubt, and the
     * files that are there are never touched.
     */
    private fun compare(job: Job, control: BackupControl): Compared {
        var mine: Pair<Long, Long>? = null
        for (entry in job.candidates) {
            val there = try {
                target.open(job.dir.folders, entry)
            } catch (e: TargetUnavailable) {
                throw e
            } catch (e: IOException) {
                null
            } ?: continue
            if (mine == null) {
                val input = openOrNull(job.source)
                if (input == null) {
                    there.close()
                    return Compared.Different
                }
                mine = try {
                    input.use { checksum(it, control) }
                } catch (e: IOException) {
                    there.close()
                    return Compared.Different
                }
                if (mine == null) {
                    there.close()
                    return Compared.Interrupted
                }
            }
            val theirs = try {
                there.use { checksum(it, control) }
            } catch (e: TargetUnavailable) {
                throw e
            } catch (e: IOException) {
                continue
            } ?: return Compared.Interrupted
            if (theirs == mine) {
                job.name = entry.name
                return Compared.Same
            }
        }
        return Compared.Different
    }

    /** Bytes and CRC32 of [input]; null when the run was asked to stop or hold part way. */
    private fun checksum(input: java.io.InputStream, control: BackupControl): Pair<Long, Long>? {
        val crc = CRC32()
        var total = 0L
        while (true) {
            if (control.hold() || control.stop()) return null
            val n = input.read(buffer)
            if (n < 0) break
            crc.update(buffer, 0, n)
            total += n
        }
        return total to crc.value
    }

    /** Lists [folders] and removes the partial files an earlier run left in it. */
    private fun load(folders: List<String>): Dir {
        val dir = Dir(folders)
        for (e in target.list(folders)) {
            if (!e.isDir && BackupLayout.isTemp(e.name)) {
                target.delete(folders, e.name)
            } else {
                dir.entries[dir.key(e.name)] = e
            }
        }
        return dir
    }

    private fun sameFile(existing: TargetEntry, s: BackupSource): Boolean =
        existing.sizeBytes == s.sizeBytes &&
            (!target.keepsModifiedTime || existing.modifiedMs <= 0 || abs(existing.modifiedMs - s.modifiedMs) <= TIME_SLACK_MS)

    private fun record(job: Job, name: String) =
        BackupRecord(job.source.key, job.source.sizeBytes, job.source.modifiedMs, BackupLayout.path(job.dir.folders, name), now())

    /**
     * One file, tried twice, read through [buffer]; the caller records it in the ledger once copied. A drive that is gone or full ends the run instead
     * ([TargetUnavailable], [TargetFull]).
     */
    private fun copyFile(job: Job, control: BackupControl, buffer: ByteArray, partial: (Long) -> Unit): Attempt {
        var last: Attempt = Attempt.Failed
        repeat(ATTEMPTS) {
            last = try {
                attempt(job, control, buffer, partial)
            } catch (e: TargetUnavailable) {
                throw e
            } catch (e: TargetFull) {
                throw e
            } catch (e: TargetReadOnly) {
                throw e
            } catch (e: TargetFileTooBig) {
                Attempt.TooBig
            } catch (e: IOException) {
                Attempt.Failed
            }
            if (last !is Attempt.Failed) return last
            // A try cut short by a stop or a hold (a halted upload's request fails) is not made again: the file ends as what cut it.
            if (control.hold()) return Attempt.Held
            if (control.stop()) return Attempt.Stopped
        }
        return last
    }

    private fun attempt(job: Job, control: BackupControl, buffer: ByteArray, partial: (Long) -> Unit): Attempt {
        val source = job.source
        val input = openOrNull(source) ?: return Attempt.Failed
        input.use {
            val file = keyed?.startFile(source) ?: target.startFile(job.dir.folders, BackupLayout.tempName(job.name))
            try {
                val crc = CRC32()
                var total = 0L
                var reported = 0L
                while (true) {
                    if (control.hold()) {
                        file.discard()
                        return Attempt.Held
                    }
                    if (control.stop()) {
                        file.discard()
                        return Attempt.Stopped
                    }
                    val n = input.read(buffer)
                    if (n < 0) break
                    file.output.write(buffer, 0, n)
                    crc.update(buffer, 0, n)
                    total += n
                    if (total - reported >= REPORT_EVERY) {
                        reported = total
                        partial(total)
                    }
                }
                val size = file.finish()
                // The bytes read, the bytes at the destination and the size the library gave must all agree.
                if (size != total || total != source.sizeBytes) {
                    file.discard()
                    return Attempt.Failed
                }
                // Then the drive is asked for the bytes back: what it gives must be what was written. A bucket checks its own
                // uploads (the server checks every part's hash, the length is asked for after the upload) and is not read back.
                when (if (file.checkedByTarget) ReadBack.Same else readsBackAs(file, crc.value, total, control, buffer)) {
                    ReadBack.Same -> Unit
                    ReadBack.Different -> {
                        file.discard()
                        return Attempt.Failed
                    }
                    ReadBack.Interrupted -> {
                        file.discard()
                        return if (control.hold()) Attempt.Held else Attempt.Stopped
                    }
                }
                file.interruptWhen { control.hold() || control.stop() }
                try {
                    file.commit(job.name, source.modifiedMs)
                } catch (e: CommitInterrupted) {
                    file.discard()
                    return if (control.hold()) Attempt.Held else Attempt.Stopped
                }
                return Attempt.Copied(total)
            } catch (e: IOException) {
                runCatching { file.discard() }
                throw e
            }
        }
    }

    private enum class ReadBack { Same, Different, Interrupted }

    private fun readsBackAs(file: TargetFile, crc: Long, bytes: Long, control: BackupControl, buffer: ByteArray): ReadBack {
        // A drive that cannot give the file back leaves the copy unchecked: it is not called a backup.
        val input = file.readBack() ?: return ReadBack.Different
        val check = CRC32()
        var total = 0L
        input.use {
            while (true) {
                if (control.hold() || control.stop()) return ReadBack.Interrupted
                val n = it.read(buffer)
                if (n < 0) break
                check.update(buffer, 0, n)
                total += n
            }
        }
        return if (total == bytes && check.value == crc) ReadBack.Same else ReadBack.Different
    }

    private fun openOrNull(source: BackupSource): java.io.InputStream? = SourceOpens.orNull(reader, source)

    private companion object {
        const val CHUNK = 256 * 1024
        const val REPORT_EVERY = 8L * 1024 * 1024
        const val ATTEMPTS = 2

        /** How many numbered neighbours ("IMG_1 (1).jpg" ...) of a name are looked at as the copy of a file. */
        const val NEIGHBOURS = 5

        /** FAT and exFAT keep modified times to two seconds. */
        const val TIME_SLACK_MS = 2_000L
    }
}

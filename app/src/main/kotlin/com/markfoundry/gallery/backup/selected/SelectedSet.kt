package com.markfoundry.gallery.backup.selected

import com.markfoundry.sealedbucket.domain.BackupRecord

/** One file of a selection that is to be backed up: its library id, and the ledger key, size and modified time it had when it was chosen. */
data class SelectedItem(val mediaId: Long, val key: String, val sizeBytes: Long, val modifiedMs: Long)

/** Why a file of the set is not backed up after a run went through it. It stays in the set until Retry or "Remove from list". */
enum class SelectedFailure {
    /** It could not be read, or the copy did not pass its check, twice. */
    NOT_COPIED,

    /** The destination refuses a file of its size. */
    TOO_BIG,

    /** It is no longer in the library (deleted, moved to the Trash or to the Vault since it was chosen). */
    GONE,
}

/** Why a chosen item is not taken at all. */
enum class SelectedRefusal {
    /** In a blurred folder and still covered: it is shown first, then backed up. */
    COVERED,
    IN_TRASH,

    /** A file another app handed over: it is not in the library, so a backup cannot read it again later. */
    NOT_IN_LIBRARY,

    /** A copy in the backup's own folder on this phone. */
    BACKUP_FOLDER,

    /** Its copy was deleted from the backup on purpose (here or on another device) and the file has not changed since: it is not sent again. */
    DELETED_FROM_CLOUD,
}

/**
 * One "Back up" of a selection. [total] is how many files went into the set, [already] how many more of the chosen ones the ledger had at that
 * moment. [mobileData]: the user allowed mobile data for this one. [id] is what a caller waits on.
 *
 * [members]: the library ids of the files that went into the set, kept for as long as the request is known: a row goes when its file is done, so
 * only this says whether an id was ever part of the request ([SelectedProgress.outcomeOf]). [copies]: for each file of it that reached the
 * destination, the ledger row that was written for it (the key, size and modified time that were backed up, and where the copy is), so a caller
 * can check that very copy again.
 */
data class SelectedRequest(
    val id: String,
    val target: String,
    val total: Int,
    val already: Int,
    val mobileData: Boolean,
    val atMs: Long,
    val members: Set<Long> = emptySet(),
    val copies: Map<Long, BackupRecord> = emptyMap(),
)

/**
 * A file of [requestId] that is not backed up yet: waiting, or failed with its reason. [uploaded]: it is in the bucket and the ledger has it, but
 * the bucket's index does not list it yet (its entry is only in this phone's journal), so a restore would not find it: it is not done.
 */
data class SelectedRow(val requestId: String, val item: SelectedItem, val failure: SelectedFailure? = null, val uploaded: Boolean = false)

/** How one file of a request ended. Only [Done] is backed up; every other answer, [NotInRequest] first of all, means nothing may be done to the phone's copy. */
sealed interface SelectedOutcome {
    /**
     * Backed up by this request's runs, or found backed up by them. [copy]: the ledger row of the copy (what was backed up: key, size, modified
     * time; where: the drive's path or the bucket's object), or null when it was not kept: then the ledger must be asked. The file may have been
     * edited since: a caller that is about to rely on the copy compares it with the file as it is now.
     */
    data class Done(val copy: BackupRecord?) : SelectedOutcome
    /** Waiting to be copied, or sent to the bucket by a run that has not yet ended and asked the index. */
    data object Pending : SelectedOutcome

    /**
     * The id was never put into this request's set: it was left out at the tap (blurred, in the Trash, too big, not in the library, already
     * backed up) or belongs to another request. This request says nothing about it.
     */
    data object NotInRequest : SelectedOutcome

    /** In the bucket, the run that sent it has ended and could not confirm that the bucket's index lists it (the index said no, or the backup's list could not be read): not listed, so not to be relied on (nothing of the phone's copy may be removed for it). */
    data object NotListed : SelectedOutcome
    data class Failed(val why: SelectedFailure) : SelectedOutcome
}

/**
 * Where one request stands. [finished]: no file of it waits to be copied or for the index to be asked; each is backed up, has failed, or is in
 * the bucket and the index, asked after the run, does not list it ([notListed]). A file that was sent to a bucket stays among [pendingIds] until
 * the run that sent it has ended and asked the index, so [finished] is never true in between. Only [SelectedOutcome.Done] means backed up: [flushFailed] says the run ended with files it could not confirm as listed.
 */
data class SelectedProgress(val request: SelectedRequest, val pendingIds: Set<Long>, val failed: Map<Long, SelectedFailure>, val notListed: Set<Long> = emptySet()) {
    val pending: Int get() = pendingIds.size
    val done: Int get() = (request.total - pending - failed.size - notListed.size).coerceAtLeast(0)
    val finished: Boolean get() = pendingIds.isEmpty()

    /**
     * Some files of this request are uploaded and the run that ended could not confirm that the bucket's index lists them (the index said no, or
     * the backup's list could not be read to vouch for the copies): not done.
     */
    val flushFailed: Boolean get() = notListed.isNotEmpty()

    /**
     * How the file with the library id [mediaId] ended in this request. **An id that was not put into this request's set is
     * [SelectedOutcome.NotInRequest], never done**: [SelectedOutcome.Done] is answered only for a member that neither waits, nor failed, nor is
     * unlisted.
     */
    fun outcomeOf(mediaId: Long): SelectedOutcome = when {
        mediaId !in request.members -> SelectedOutcome.NotInRequest
        mediaId in pendingIds -> SelectedOutcome.Pending
        mediaId in notListed -> SelectedOutcome.NotListed
        else -> failed[mediaId]?.let(SelectedOutcome::Failed) ?: SelectedOutcome.Done(request.copies[mediaId])
    }
}

/**
 * Every selection that was asked to be backed up and is not finished and forgotten: the requests, and one row per file still to do. A file's row
 * goes the moment the ledger has it (a drive) or the bucket's index lists it (a bucket). Pure and immutable: [SelectedStore] keeps one and writes each change down.
 */
data class SelectedSet(
    val requests: List<SelectedRequest> = emptyList(),
    val rows: List<SelectedRow> = emptyList(),
    /** The destinations whose selections the user stopped: they wait for "Back up" on the card, and are not started again when the app opens. */
    val held: Set<String> = emptySet(),
    /**
     * The destinations with files that were sent since their index was last asked ([uploaded] until [asked] or [listed]): the run that sent them
     * has not ended yet, or was killed before it could ask. Their sent files are neither listed nor "not listed" yet: they still wait.
     */
    val unasked: Set<String> = emptySet(),
) {
    fun progress(requestId: String): SelectedProgress? {
        val request = requests.firstOrNull { it.id == requestId } ?: return null
        val mine = rows.filter { it.requestId == requestId }
        // A file that was sent counts as waiting until the run that sent it has asked the index: only then is it known to be listed (done) or not.
        val asked = request.target !in unasked
        return SelectedProgress(
            request,
            pendingIds = mine.filter { it.failure == null && !(it.uploaded && asked) }.mapTo(LinkedHashSet()) { it.item.mediaId },
            failed = mine.filter { it.failure != null }.associate { it.item.mediaId to it.failure!! },
            notListed = mine.filter { it.uploaded && asked }.mapTo(LinkedHashSet()) { it.item.mediaId },
        )
    }

    private fun targetOf(row: SelectedRow): String? = requests.firstOrNull { it.id == row.requestId }?.target

    /** The rows of [target]'s requests. */
    fun rowsOf(target: String): List<SelectedRow> {
        val ids = requests.filter { it.target == target }.mapTo(HashSet()) { it.id }
        return rows.filter { it.requestId in ids }
    }

    /**
     * The library ids a run for [target] takes now, each once: the files that wait, and those that are uploaded and not listed yet (the engine does
     * not copy them again; the run's end tries the bucket's index once more). [mobileDataOnly]: a run that may be on mobile data takes only the
     * requests that were allowed it.
     */
    fun pendingIds(target: String, mobileDataOnly: Boolean): List<Long> {
        val ids = requests.filter { it.target == target && (!mobileDataOnly || it.mobileData) }.mapTo(HashSet()) { it.id }
        return rows.filter { it.failure == null && it.requestId in ids }.map { it.item.mediaId }.distinct()
    }

    /** Whether a file of [target] waits for a run. */
    fun waits(target: String): Boolean = rowsOf(target).any { it.failure == null }

    /**
     * Whether the app starts the work for [target] again by itself when it opens: files wait, the user did not stop them, and no work for a
     * selection is queued or running ([workActive]). It is what puts right a kill that came after a request was written and before its work was
     * queued.
     */
    fun resumesOnOpen(target: String, workActive: Boolean): Boolean = !workActive && target !in held && waits(target)

    /**
     * A new request also lets a stopped set of its destination go on: the user asked for a backup again. Its members are [items], unless the request
     * brings them (one read back from the file, whose finished rows are gone).
     */
    fun added(request: SelectedRequest, items: List<SelectedItem>): SelectedSet = copy(
        requests = requests.filterNot { it.id == request.id } + if (request.members.isEmpty()) request.copy(members = items.mapTo(LinkedHashSet()) { it.mediaId }) else request,
        rows = rows.filterNot { it.requestId == request.id } + items.map { SelectedRow(request.id, it) },
        held = held - request.target,
    ).pruned()

    /** The user pressed Stop: what waits of [target] stays in the set and is not started again until it is asked for ([released], [added], [retried]). */
    fun stopped(target: String): SelectedSet = if (waits(target)) copy(held = held + target) else this

    /** "Back up" on the card: the set of [target] may run again. */
    fun released(target: String): SelectedSet = if (target in held) copy(held = held - target) else this

    /** [mediaIds] are in the ledger of [target]: their rows go, in every request for it. */
    fun done(target: String, mediaIds: Collection<Long>): SelectedSet {
        val gone = mediaIds.toHashSet()
        return copy(rows = rows.filterNot { it.item.mediaId in gone && targetOf(it) == target }).tidy().pruned()
    }

    /** A destination with no sent file left has nothing to ask its index about. */
    private fun tidy(): SelectedSet {
        val still = unasked.filterTo(LinkedHashSet()) { t -> rowsOf(t).any { it.uploaded } }
        return if (still.size == unasked.size) this else copy(unasked = still)
    }

    /**
     * The ledger row [record] was written for the file [mediaId] of [target]: kept with every request that still has a row for it (waiting,
     * failed or sent). **Never with a request in which the file is done already**: that request's copy is the one it was done on, and a later
     * upload of the file (edited since, and perhaps not listed yet) is another request's business.
     */
    fun copied(target: String, mediaId: Long, record: BackupRecord): SelectedSet =
        copy(requests = requests.map { r -> if (r.target == target && rows.any { it.requestId == r.id && it.item.mediaId == mediaId }) r.copy(copies = r.copies + (mediaId to record)) else r })

    /**
     * [mediaIds] of [target] were marked as sent ([uploaded]) and their copy cannot be vouched for any more (the ledger no longer has the row that
     * was recorded for it: the bucket was set up again, or its records were cleared): they wait to be sent again, and the row kept for them goes.
     */
    fun unsent(target: String, mediaIds: Collection<Long>): SelectedSet {
        val back = mediaIds.toHashSet()
        val mine = rows.filter { it.uploaded && it.item.mediaId in back && targetOf(it) == target }
        if (mine.isEmpty()) return this
        val byRequest = mine.groupBy({ it.requestId }, { it.item.mediaId })
        return copy(
            rows = rows.map { if (it.uploaded && it.item.mediaId in back && targetOf(it) == target) it.copy(uploaded = false) else it },
            requests = requests.map { r -> byRequest[r.id]?.let { ids -> r.copy(copies = r.copies - ids.toSet()) } ?: r },
        ).tidy()
    }

    /** [mediaIds] are in the bucket of [target] and in the ledger, and not in the bucket's index yet: kept, marked, until [listed]. */
    fun uploaded(target: String, mediaIds: Collection<Long>): SelectedSet {
        val up = mediaIds.toHashSet()
        if (rows.none { it.item.mediaId in up && targetOf(it) == target }) return this
        return copy(rows = rows.map { if (it.item.mediaId in up && targetOf(it) == target) it.copy(uploaded = true, failure = null) else it }, unasked = unasked + target)
    }

    /** The run that sent files to [target] has ended without a yes from its index (it said no, or it could not be asked): the sent files are not confirmed as listed. */
    fun asked(target: String): SelectedSet = if (target in unasked) copy(unasked = unasked - target) else this

    /** The bucket's index of [target] holds every file it was sent: the uploaded files are done. */
    fun listed(target: String): SelectedSet = copy(rows = rows.filterNot { it.uploaded && targetOf(it) == target }, unasked = unasked - target).pruned()

    fun failed(target: String, mediaId: Long, why: SelectedFailure): SelectedSet =
        copy(rows = rows.map { if (it.item.mediaId == mediaId && targetOf(it) == target) it.copy(failure = why, uploaded = false) else it }).tidy()

    /** Retry: every failed file of [target] waits again. */
    fun retried(target: String): SelectedSet = copy(rows = rows.map { if (it.failure != null && targetOf(it) == target) it.copy(failure = null) else it }, held = held - target)

    /** "Remove from list": what is not backed up of [target] is forgotten, with its requests. What was backed up stays backed up. */
    fun forgotten(target: String): SelectedSet {
        val mine = requests.filter { it.target == target }.mapTo(HashSet()) { it.id }
        return copy(requests = requests.filterNot { it.id in mine }, rows = rows.filterNot { it.requestId in mine }, held = held - target, unasked = unasked - target)
    }

    /** The destination is [target] now: a set that was made for another one can no longer run, and goes. */
    fun keptOnly(target: String): SelectedSet {
        val kept = requests.filter { it.target == target }
        val ids = kept.mapTo(HashSet()) { it.id }
        return if (kept.size == requests.size) this else copy(requests = kept, rows = rows.filter { it.requestId in ids }, held = held.intersect(setOf(target)), unasked = unasked.intersect(setOf(target)))
    }

    /** A request with no rows left is finished: the newest [KEEP_FINISHED] stay known (a caller may still ask how one ended), older ones go. */
    private fun pruned(): SelectedSet {
        val open = rows.mapTo(HashSet()) { it.requestId }
        val finished = requests.filter { it.id !in open }
        if (finished.size <= KEEP_FINISHED) return this
        val drop = finished.sortedBy { it.atMs }.take(finished.size - KEEP_FINISHED).mapTo(HashSet()) { it.id }
        return copy(requests = requests.filterNot { it.id in drop })
    }

    companion object {
        const val KEEP_FINISHED = 8
    }
}

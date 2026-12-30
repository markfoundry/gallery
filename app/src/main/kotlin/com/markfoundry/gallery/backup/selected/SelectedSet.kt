package com.markfoundry.gallery.backup.selected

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
}

/**
 * One "Back up" of a selection. [total] is how many files went into the set, [already] how many more of the chosen ones the ledger had at that
 * moment. [mobileData]: the user allowed mobile data for this one. [id] is what a caller waits on.
 */
data class SelectedRequest(val id: String, val target: String, val total: Int, val already: Int, val mobileData: Boolean, val atMs: Long)

/** A file of [requestId] that is not backed up yet: waiting, or failed with its reason. */
data class SelectedRow(val requestId: String, val item: SelectedItem, val failure: SelectedFailure? = null)

/** How one file of a request ended. */
sealed interface SelectedOutcome {
    data object Done : SelectedOutcome
    data object Pending : SelectedOutcome
    data class Failed(val why: SelectedFailure) : SelectedOutcome
}

/** Where one request stands. [finished]: every file is backed up or has failed; nothing of it waits for a run. */
data class SelectedProgress(val request: SelectedRequest, val pendingIds: Set<Long>, val failed: Map<Long, SelectedFailure>) {
    val pending: Int get() = pendingIds.size
    val done: Int get() = (request.total - pending - failed.size).coerceAtLeast(0)
    val finished: Boolean get() = pendingIds.isEmpty()

    /** For a file that was put into this request's set. */
    fun outcomeOf(mediaId: Long): SelectedOutcome = when {
        mediaId in pendingIds -> SelectedOutcome.Pending
        else -> failed[mediaId]?.let(SelectedOutcome::Failed) ?: SelectedOutcome.Done
    }
}

/**
 * Every selection that was asked to be backed up and is not finished and forgotten: the requests, and one row per file still to do. A file leaves
 * the set the moment the ledger has it. Pure and immutable: [SelectedStore] keeps one and writes each change down.
 */
data class SelectedSet(val requests: List<SelectedRequest> = emptyList(), val rows: List<SelectedRow> = emptyList()) {
    fun progress(requestId: String): SelectedProgress? {
        val request = requests.firstOrNull { it.id == requestId } ?: return null
        val mine = rows.filter { it.requestId == requestId }
        return SelectedProgress(request, mine.filter { it.failure == null }.mapTo(LinkedHashSet()) { it.item.mediaId }, mine.filter { it.failure != null }.associate { it.item.mediaId to it.failure!! })
    }

    private fun targetOf(row: SelectedRow): String? = requests.firstOrNull { it.id == row.requestId }?.target

    /** The rows of [target]'s requests. */
    fun rowsOf(target: String): List<SelectedRow> {
        val ids = requests.filter { it.target == target }.mapTo(HashSet()) { it.id }
        return rows.filter { it.requestId in ids }
    }

    /**
     * The library ids a run for [target] takes now, each once: the files that wait. [mobileDataOnly]: a run that may be on mobile data takes only the
     * requests that were allowed it.
     */
    fun pendingIds(target: String, mobileDataOnly: Boolean): List<Long> {
        val ids = requests.filter { it.target == target && (!mobileDataOnly || it.mobileData) }.mapTo(HashSet()) { it.id }
        return rows.filter { it.failure == null && it.requestId in ids }.map { it.item.mediaId }.distinct()
    }

    fun added(request: SelectedRequest, items: List<SelectedItem>): SelectedSet =
        copy(requests = requests.filterNot { it.id == request.id } + request, rows = rows.filterNot { it.requestId == request.id } + items.map { SelectedRow(request.id, it) }).pruned()

    /** [mediaIds] are in the ledger of [target]: their rows go, in every request for it. */
    fun done(target: String, mediaIds: Collection<Long>): SelectedSet {
        val gone = mediaIds.toHashSet()
        return copy(rows = rows.filterNot { it.item.mediaId in gone && targetOf(it) == target }).pruned()
    }

    fun failed(target: String, mediaId: Long, why: SelectedFailure): SelectedSet =
        copy(rows = rows.map { if (it.item.mediaId == mediaId && targetOf(it) == target) it.copy(failure = why) else it })

    /** Retry: every failed file of [target] waits again. */
    fun retried(target: String): SelectedSet = copy(rows = rows.map { if (it.failure != null && targetOf(it) == target) it.copy(failure = null) else it })

    /** "Remove from list": what is not backed up of [target] is forgotten, with its requests. What was backed up stays backed up. */
    fun forgotten(target: String): SelectedSet {
        val mine = requests.filter { it.target == target }.mapTo(HashSet()) { it.id }
        return copy(requests = requests.filterNot { it.id in mine }, rows = rows.filterNot { it.requestId in mine })
    }

    /** The destination is [target] now: a set that was made for another one can no longer run, and goes. */
    fun keptOnly(target: String): SelectedSet {
        val kept = requests.filter { it.target == target }
        val ids = kept.mapTo(HashSet()) { it.id }
        return if (kept.size == requests.size) this else copy(requests = kept, rows = rows.filter { it.requestId in ids })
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

package com.markfoundry.gallery.freeup

/** The store counted for the screens (pure, so the counts are tests). Every count is of records, which are settled from MediaStore. */
object FreeUpCounts {
    /**
     * The Ready, Result and card numbers for [destination] at [nowMs]: only what can really move counts as checked. [refused]: the
     * backup's bucket when it cannot be used now (then there is no [destination]). [leaving]: the object ids being deleted from the cloud
     * ([BucketCopies.leaving]; none for a drive): a checked photo whose copy is one of them is not counted as checked, and with null (it
     * cannot be read now) none is, so the Move button never counts a copy that is about to go.
     */
    fun summary(
        records: List<FreeUpRecord>,
        destination: FreeUpDestination?,
        nowMs: Long,
        refused: RefusedBucket? = null,
        inFull: Boolean,
        quick: Boolean = false,
        leaving: Set<String>? = emptySet(),
    ): FreeUpSummary {
        // Said whatever the backup goes to now (none, another bucket, a drive): photos in Trash whose bucket copy was gone after their
        // move, with the batches that put exactly those back, and those whose copy has not been looked at since.
        val gone = records.filter { it.state == FreeUpState.IN_TRASH && FreeUpMover.isGoneBatch(it.batch) }
        val goneBatches = gone.map { it.batch }.distinct().sorted()
        val pending = AfterMoveLook.pending(records)
        val notLooked = pending.size
        // Of a bucket or key the backup no longer uses: never "your bucket" on the card and the pages.
        val goneElsewhere = gone.count { elsewhere(it, destination, refused) }
        val notLookedElsewhere = pending.count { elsewhere(it, destination, refused) }
        // And those it may have moved there after they changed: recovery keeps them current (taken out, trashed again, deleted).
        val maybeChanged = records.filter { it.isChangedThenTrashed }
        val changedThenTrashed = maybeChanged.size
        val changedThenTrashedEndsSec = maybeChanged.map { it.expiresSec }.filter { it > 0 }.minOrNull() ?: 0L
        if (destination == null) {
            return FreeUpSummary(
                destination = null, copyGone = gone.size, goneBatches = goneBatches, notLookedAfter = notLooked,
                goneElsewhere = goneElsewhere, notLookedElsewhere = notLookedElsewhere, refusedBucket = refused, changedThenTrashed = changedThenTrashed,
                changedThenTrashedEndsSec = changedThenTrashedEndsSec,
            )
        }
        val here = records.filter { it.target == destination.target }
        // What the move takes: read as far as the choices ask now ([inFull]), so the Move button never promises more. A Quick-checked
        // record counts only while the kept choices ask for the Quick check ([quick]).
        val staying = if (leaving == null) emptyList() else here.filterNot { FreeUpRules.isLeaving(it.destPath, leaving) }
        val movable = FreeUpRules.batches(staying, destination, nowMs, inFull = inFull, quick = quick).flatten()
        val noMatch = here.filter { it.state == FreeUpState.NO_MATCH && it.stamp == destination.stamp }
        val inTrash = here.filter { it.state == FreeUpState.IN_TRASH }
        val freed = here.filter { it.state == FreeUpState.FREED }
        return FreeUpSummary(
            destination = destination,
            verified = movable.size,
            verifiedSpot = movable.count { it.readLevel == ReadLevel.SPOT },
            verifiedQuick = movable.count { it.readLevel == ReadLevel.QUICK },
            verifiedIds = movable.mapTo(HashSet()) { it.mediaId },
            verifiedBytes = movable.sumOf { it.sizeBytes },
            verifiedUntilMs = movable.minOfOrNull { it.verifiedAt + FreeUpLimits.VALID_MS } ?: 0L,
            noMatch = noMatch.mapNotNull { it.why }.groupingBy { it }.eachCount(),
            // A bucket's copy of an unchanged file has the same name: a backup would find it again, so nothing is backed up again.
            backUpAgain = if (destination.isBucket) 0 else noMatch.count { it.why?.backUpAgain == true },
            moving = here.count { it.state == FreeUpState.MOVING },
            inTrash = inTrash.size,
            inTrashBytes = inTrash.sumOf { it.sizeBytes },
            trashEndsSec = inTrash.map { it.expiresSec }.filter { it > 0 }.minOrNull() ?: 0L,
            freed = freed.size,
            freedBytes = freed.sumOf { it.sizeBytes },
            left = here.count { it.state == FreeUpState.LEFT },
            copyGone = gone.size,
            goneBatches = goneBatches,
            notLookedAfter = notLooked,
            goneElsewhere = goneElsewhere,
            notLookedElsewhere = notLookedElsewhere,
            changedThenTrashed = changedThenTrashed,
            changedThenTrashedEndsSec = changedThenTrashedEndsSec,
        )
    }

    /**
     * [summary] of [store]'s records, read as far as the kept choices ask ([FreeUpStore.options]; none kept or unreadable: not in
     * full, and the move then moves nothing).
     */
    fun summaryOf(store: FreeUpStore, destination: FreeUpDestination?, nowMs: Long, refused: RefusedBucket?, leaving: Set<String>? = emptySet()): FreeUpSummary =
        store.options().let { o -> summary(store.all(), destination, nowMs, refused, inFull = o?.checkVideosInFull == true, quick = o?.method == CheckMethod.QUICK, leaving = leaving) }

    /**
     * The records of [ids] a permanent delete's note is made of: [FreeUpState.IN_TRASH], changed while moved and left in Trash, maybe
     * moved after they changed ([FreeUpRecord.isChangedThenTrashed]), and [FreeUpState.MOVING] (not settled: it makes the note unknown).
     * The service reads their rows; [trashNote] takes the same set.
     */
    fun atDelete(records: List<FreeUpRecord>, ids: Collection<Long>): List<FreeUpRecord> {
        val wanted = ids.toHashSet()
        return records.filter { it.mediaId in wanted && (it.state == FreeUpState.IN_TRASH || it.isChangedLeft || it.isChangedThenTrashed || it.state == FreeUpState.MOVING) }
    }

    /**
     * For a permanent delete's confirm: of [ids] about to be deleted for good, those Free up space moved there itself (whose check
     * after the move passed) and whose row in Trash is still the one it put there ([rows], one query: [FreeUpRules.stillAsMoved]),
     * and those it moved there, or may have moved there, after they changed and that are still in that trash ([FreeUpRules.sameTrash]):
     * no checked copy.
     * [rows] null (MediaStore did not answer), without an entry for one of those records (a row with no size), or a record of them
     * still [FreeUpState.MOVING] (its settle could not be written, or no one settled it yet: whether its bytes in Trash are the checked
     * ones is not known) counts nothing: the note is [FreeUpTrashNote.unknown], so the confirm asks and says it cannot tell.
     * [destination] names their copy's drive when it is the current one; "" when it is not known. [looks] is what [CopyReader.look]
     * gave for [trashCopies], null when not looked at. [refused]: the backup's bucket when it cannot be used now.
     */
    fun trashNote(
        records: List<FreeUpRecord>,
        ids: Collection<Long>,
        destination: FreeUpDestination?,
        looks: Map<String, CopyLook>? = null,
        rows: Map<Long, LocalRow?>? = null,
        refused: RefusedBucket? = null,
    ): FreeUpTrashNote? {
        // MediaStore did not answer, left out a row it could not give a size for, or a record is still MOVING: whether that one is the
        // photo moved and checked (or a changed one with no checked copy) cannot be told, so the note says so and the confirm asks.
        val asked = atDelete(records, ids)
        if (rows == null || asked.any { it.mediaId !in rows || it.state == FreeUpState.MOVING }) {
            return if (asked.isEmpty()) null else FreeUpTrashNote(0, "", unknown = true)
        }
        val all = inTrash(records, ids, rows)
        val changed = inSameTrash(records, ids, rows) { it.isChangedLeft }
        val changedThenTrashed = inSameTrash(records, ids, rows) { it.isChangedThenTrashed }
        if (all.isEmpty() && changed.isEmpty() && changedThenTrashed.isEmpty()) return null
        // Those whose bucket copy was not found after their move are never vouched for: counted apart, with a line of their own.
        val (gone, ours) = all.partition { FreeUpMover.isGoneBatch(it.batch) }
        val current = destination?.takeIf { d -> ours.isNotEmpty() && ours.all { it.target == d.target } }
        val name = current?.name.orEmpty()
        // Freed against a bucket (whatever the backup goes to now): never looked at here, whatever a look says.
        val inBucket = ours.count { it.ofBucket }
        val bucket = ours.isNotEmpty() && inBucket == ours.size
        val seen = if (current != null && !bucket) looks else null
        val found = seen?.let { l -> ours.map { l[it.destPath] ?: CopyLook.NOT_CHECKED } }.orEmpty()
        val checked = ours.map { it.verifiedAt }.filter { it > 0 }
        // The same bucket under another key is another one too: its target alone does not say.
        val elsewhereCount = if (bucket) ours.count { elsewhere(it, destination, refused) } else 0
        val elsewhere = elsewhereCount > 0
        return FreeUpTrashNote(
            count = ours.size,
            quick = if (bucket) ours.count { it.readLevel == ReadLevel.QUICK } else 0,
            destination = name,
            firstCheckedMs = checked.minOrNull() ?: 0,
            lastCheckedMs = checked.maxOrNull() ?: 0,
            looked = seen != null && found.any { it != CopyLook.NOT_CHECKED },
            notFound = found.count { it == CopyLook.MISSING || it == CopyLook.OTHER_SIZE },
            notListed = if (seen == null) 0 else found.count { it == CopyLook.NOT_CHECKED },
            changed = changed.size,
            bucket = bucket,
            mixed = inBucket in 1 until ours.size,
            gone = gone.size,
            notLookedAfter = AfterMoveLook.pending(ours).size,
            elsewhere = elsewhere,
            elsewhereCount = elsewhereCount,
            refusedNow = refused?.refusal?.takeIf { bucket && destination == null && !elsewhere },
            goneElsewhere = gone.any { elsewhere(it, destination, refused) },
            notLookedElsewhere = AfterMoveLook.pending(ours).any { elsewhere(it, destination, refused) },
            changedThenTrashed = changedThenTrashed.size,
        )
    }

    /** The copies [trashNote] looks at: those of [ids] it counts as freed, when all were copied to [destination] (path to size). */
    fun trashCopies(records: List<FreeUpRecord>, ids: Collection<Long>, destination: FreeUpDestination, rows: Map<Long, LocalRow?>? = null): Map<String, Long> {
        if (rows == null) return emptyMap()
        // As trashNote counts them: a bucket's photo whose copy was gone after its move is said apart, and keeps no drive from a look.
        val ours = inTrash(records, ids, rows).filterNot { FreeUpMover.isGoneBatch(it.batch) }
        if (ours.isEmpty() || ours.any { it.target != destination.target }) return emptyMap()
        return ours.associate { it.destPath to it.sizeBytes }
    }

    /**
     * [FreeUpState.IN_TRASH] records of [ids] whose row in Trash is no longer the one Free up space put there (taken out, edited and
     * trashed again; another trash): [FreeUpState.LEFT] with [FreeUpWhy.PHOTO_CHANGED], never counted, named or freed again.
     */
    fun notOursAnyMore(records: List<FreeUpRecord>, ids: Collection<Long>, rows: Map<Long, LocalRow?>): List<FreeUpRecord> {
        val wanted = ids.toHashSet()
        return records.filter { r ->
            r.state == FreeUpState.IN_TRASH && r.mediaId in wanted && rows[r.mediaId]?.let { it.trashed && !FreeUpRules.stillAsMoved(r, it) } == true
        }.map { it.copy(state = FreeUpState.LEFT, why = FreeUpWhy.PHOTO_CHANGED) }
    }

    private fun inTrash(records: List<FreeUpRecord>, ids: Collection<Long>, rows: Map<Long, LocalRow?>): List<FreeUpRecord> {
        val wanted = ids.toHashSet()
        return records.filter { r ->
            r.state == FreeUpState.IN_TRASH && r.mediaId in wanted && rows[r.mediaId]?.let { FreeUpRules.stillAsMoved(r, it) } == true
        }
    }

    /** Records of [ids] that are [which] and still in the trash they were found in. */
    private fun inSameTrash(records: List<FreeUpRecord>, ids: Collection<Long>, rows: Map<Long, LocalRow?>, which: (FreeUpRecord) -> Boolean): List<FreeUpRecord> {
        val wanted = ids.toHashSet()
        return records.filter { r ->
            which(r) && r.mediaId in wanted && rows[r.mediaId]?.let { FreeUpRules.sameTrash(r, it) } == true
        }
    }

    /**
     * [r] was moved against a bucket, a key or a drive the backup does not go to now: not [destination]'s (its target and stamp), nor
     * the bucket the backup goes to but cannot use now ([refused]). With neither, every one is.
     */
    fun elsewhere(r: FreeUpRecord, destination: FreeUpDestination?, refused: RefusedBucket?): Boolean = when {
        destination != null -> r.target != destination.target || r.stamp != destination.stamp
        // Its key cannot be read now, so any of its target is the backup's bucket's.
        refused != null -> r.target != refused.target
        else -> true
    }

    /** The Freed up list: what left the phone, newest first. */
    fun freed(records: List<FreeUpRecord>): List<FreeUpRecord> = records.filter { it.state == FreeUpState.FREED }.sortedByDescending { it.freedAt }

    /** "Show them": the items whose copy did not match at [destination]. */
    fun noMatches(records: List<FreeUpRecord>, destination: FreeUpDestination?): List<FreeUpRecord> =
        if (destination == null) emptyList() else records.filter { it.state == FreeUpState.NO_MATCH && it.target == destination.target && it.stamp == destination.stamp }
}

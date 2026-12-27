package com.markfoundry.gallery.freeup

/** The store counted for the screens (pure, so the counts are tests). Every count is of records, which are settled from MediaStore. */
object FreeUpCounts {
    /** The Ready, Result and card numbers for [destination] at [nowMs]: only what can really move counts as checked. */
    fun summary(records: List<FreeUpRecord>, destination: FreeUpDestination?, nowMs: Long): FreeUpSummary {
        if (destination == null) return FreeUpSummary(destination = null)
        val here = records.filter { it.target == destination.target }
        val movable = FreeUpRules.batches(here, destination, nowMs).flatten()
        val noMatch = here.filter { it.state == FreeUpState.NO_MATCH && it.stamp == destination.stamp }
        val inTrash = here.filter { it.state == FreeUpState.IN_TRASH }
        val freed = here.filter { it.state == FreeUpState.FREED }
        return FreeUpSummary(
            destination = destination,
            verified = movable.size,
            verifiedBytes = movable.sumOf { it.sizeBytes },
            verifiedUntilMs = movable.minOfOrNull { it.verifiedAt + FreeUpLimits.VALID_MS } ?: 0L,
            noMatch = noMatch.mapNotNull { it.why }.groupingBy { it }.eachCount(),
            backUpAgain = noMatch.count { it.why?.backUpAgain == true },
            moving = here.count { it.state == FreeUpState.MOVING },
            inTrash = inTrash.size,
            inTrashBytes = inTrash.sumOf { it.sizeBytes },
            trashEndsSec = inTrash.map { it.expiresSec }.filter { it > 0 }.minOrNull() ?: 0L,
            freed = freed.size,
            freedBytes = freed.sumOf { it.sizeBytes },
            left = here.count { it.state == FreeUpState.LEFT },
        )
    }

    /**
     * For the Trash screen's confirm: of [ids] about to be deleted for good, those Free up space moved there itself (whose check
     * after the move passed). [destination] names their copy's drive when it is the current one; "" when it is not known.
     */
    fun trashNote(records: List<FreeUpRecord>, ids: Collection<Long>, destination: FreeUpDestination?): FreeUpTrashNote? {
        val wanted = ids.toHashSet()
        val ours = records.filter { it.state == FreeUpState.IN_TRASH && it.mediaId in wanted }
        if (ours.isEmpty()) return null
        val name = if (destination != null && ours.all { it.target == destination.target }) destination.name else ""
        return FreeUpTrashNote(ours.size, name)
    }

    /** The Freed up list: what left the phone, newest first. */
    fun freed(records: List<FreeUpRecord>): List<FreeUpRecord> = records.filter { it.state == FreeUpState.FREED }.sortedByDescending { it.freedAt }

    /** "Show them": the items whose copy did not match at [destination]. */
    fun noMatches(records: List<FreeUpRecord>, destination: FreeUpDestination?): List<FreeUpRecord> =
        if (destination == null) emptyList() else records.filter { it.state == FreeUpState.NO_MATCH && it.target == destination.target && it.stamp == destination.stamp }
}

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
     * For a permanent delete's confirm: of [ids] about to be deleted for good, those Free up space moved there itself (whose check
     * after the move passed). [destination] names their copy's drive when it is the current one; "" when it is not known. [looks]
     * is what [CopyReader.look] gave for [trashCopies] just now, null when the drive was not looked at.
     */
    fun trashNote(
        records: List<FreeUpRecord>,
        ids: Collection<Long>,
        destination: FreeUpDestination?,
        looks: Map<String, CopyLook>? = null,
    ): FreeUpTrashNote? {
        val ours = inTrash(records, ids)
        if (ours.isEmpty()) return null
        val current = destination?.takeIf { d -> ours.all { it.target == d.target } }
        val name = current?.name.orEmpty()
        val seen = if (current != null) looks else null
        val found = seen?.let { l -> ours.map { l[it.destPath] ?: CopyLook.NOT_CHECKED } }.orEmpty()
        val checked = ours.map { it.verifiedAt }.filter { it > 0 }
        return FreeUpTrashNote(
            count = ours.size,
            destination = name,
            firstCheckedMs = checked.minOrNull() ?: 0,
            lastCheckedMs = checked.maxOrNull() ?: 0,
            looked = seen != null && found.any { it != CopyLook.NOT_CHECKED },
            notFound = found.count { it == CopyLook.MISSING || it == CopyLook.OTHER_SIZE },
            notListed = if (seen == null) 0 else found.count { it == CopyLook.NOT_CHECKED },
        )
    }

    /** The copies [trashNote] looks at: those of [ids] Free up space moved, when all were copied to [destination] (path to size). */
    fun trashCopies(records: List<FreeUpRecord>, ids: Collection<Long>, destination: FreeUpDestination): Map<String, Long> {
        val ours = inTrash(records, ids)
        if (ours.isEmpty() || ours.any { it.target != destination.target }) return emptyMap()
        return ours.associate { it.destPath to it.sizeBytes }
    }

    private fun inTrash(records: List<FreeUpRecord>, ids: Collection<Long>): List<FreeUpRecord> {
        val wanted = ids.toHashSet()
        return records.filter { it.state == FreeUpState.IN_TRASH && it.mediaId in wanted }
    }

    /** The Freed up list: what left the phone, newest first. */
    fun freed(records: List<FreeUpRecord>): List<FreeUpRecord> = records.filter { it.state == FreeUpState.FREED }.sortedByDescending { it.freedAt }

    /** "Show them": the items whose copy did not match at [destination]. */
    fun noMatches(records: List<FreeUpRecord>, destination: FreeUpDestination?): List<FreeUpRecord> =
        if (destination == null) emptyList() else records.filter { it.state == FreeUpState.NO_MATCH && it.target == destination.target && it.stamp == destination.stamp }
}

package com.markfoundry.gallery.data

/** Whether a camera details pass may drop rows ([prune]) and the volumes to remember afterwards ([volumes]). */
data class PruneDecision(val prune: Boolean, val volumes: Set<String>)

/** What a pass knows about the list it was given: how much of the library the user lets it see, and the volumes mounted when it was read. */
data class PruneScope(val access: Access, val mounted: Set<String>?)

/**
 * The camera details are a cache keyed by MediaStore id, and a photo missing from the list a pass was given is only
 * "gone" when that list is the whole library. Two things make it partial (docs/STATS.md): the user let the app see only
 * some photos ([Access.PARTIAL]), and a memory card or USB drive that held photos is not mounted. The second leaves no
 * trace in a row (it has no volume), so the volumes seen at earlier passes are kept next to the rows, as People and Tags
 * do for their own data. A cost, never a loss: a dropped row is read again, but a Stats screen that empties itself
 * every time the card is out is worse than one that keeps a few rows too long.
 */
object CameraPrune {
    /**
     * [mounted]: the external volumes Android has mounted now (null when it will not say); [known]: the volumes the stored
     * rows may belong to. Prune only with full access, known volumes and every known one mounted.
     */
    fun decide(access: Access, mounted: Set<String>?, known: Set<String>): PruneDecision {
        val volumes = if (mounted == null) known else known + mounted
        val prune = access == Access.FULL && mounted != null && mounted.containsAll(known)
        return PruneDecision(prune, volumes)
    }

    /**
     * The volumes read before and after the library: a card that came or went in between makes the list one of neither,
     * so only the volumes present both times count. Null when either read failed.
     */
    fun stable(before: Set<String>?, after: Set<String>?): Set<String>? =
        if (before == null || after == null) null else before intersect after
}

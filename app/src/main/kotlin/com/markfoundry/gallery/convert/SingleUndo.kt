package com.markfoundry.gallery.convert

/** What a single conversion or compression made, as much as Undo needs to take it back. */
sealed interface SingleDone {
    /**
     * [storesOnHeic]: the stores (albums, tags, People, dates) were moved to the HEIC because the JPG goes, or went, to Trash.
     * False when the JPG was kept or Trash was declined: they are on the JPG. Whether the JPG is in Trash right now is read
     * when Undo runs, never taken from here: the owner may answer the system's dialog long after the run ended.
     */
    data class Converted(val change: IdChange, val fate: JpgFate, val storesOnHeic: Boolean) : SingleDone

    data class CompressedCopy(val copyId: Long) : SingleDone

    data class CompressedReplace(val itemId: Long) : SingleDone
}

/**
 * Undo of a single run, as steps in a safe order: the JPG comes back from Trash and is confirmed there before the stores
 * go back to it and the HEIC is deleted, so there is always one picture. A HEIC is never deleted while its JPG is in Trash or
 * gone: then it is the only copy that is not in Trash. A step that fails stops that photo's undo.
 */
object SingleUndo {
    const val UNDONE_DELETED = "Undone. The new file is deleted."
    const val UNDONE_TRASHED = "Undone. The JPG is back and the HEIC is deleted."
    const val UNDONE_REPLACE = "Undone. The original is back."
    const val UNDONE_REPLACE_ALL = "Undone. The original is back, with the changes made after it taken back too."
    const val NOT_BACK = "Could not bring the JPG back from Trash. The HEIC stays."
    const val NOT_MOVED_BACK = "The JPG is back, but its tags or albums could not move back to it, so the HEIC stays."
    const val JPG_NOT_THERE = "The JPG is not in the library, so the HEIC stays."
    const val NOT_DELETED = "Could not delete the new file."
    const val NOT_PUT_BACK = "Could not put the original back."
    const val SAVED_AS_COPY = "The photo was changed since, so the original was saved as a copy next to it instead."

    sealed interface Step {
        /** The JPG is out of Trash: asked for only when it is in Trash when this runs; it must be in the library after. */
        data class RestoreJpg(val id: Long) : Step

        data class ReverseRemap(val change: IdChange) : Step

        /** [jpg]: the JPG this HEIC came from, which must be in the library and not in Trash for the HEIC to go; null for a compressed copy. */
        data class DeleteNew(val id: Long, val jpg: Long? = null) : Step

        data class PutOriginalBack(val id: Long) : Step
    }

    /** One list of steps per photo. */
    class Plan(val units: List<List<Step>>)

    interface Port {
        /** IS_TRASHED of the row now; null when there is no such row. */
        fun inTrash(id: Long): Boolean?

        /** Asks the system to bring all of [ids] back from Trash in one request and waits for the answer. */
        suspend fun restoreAll(ids: List<Long>)

        /** Moves the stores back to the JPG's id (and flushes them to disk); false when a store did not take it back. */
        fun reverseRemap(change: IdChange): Boolean

        /** Deletes a file the app made; true when it is gone. */
        fun delete(id: Long): Boolean

        suspend fun putOriginalBack(id: Long): PutBack
    }

    /** What putting the original back did: [DONE_WITH_LATER] when later changes of the same photo (a removed location) were taken back with it. */
    enum class PutBack { FAILED, DONE, DONE_WITH_LATER, SAVED_AS_COPY }

    class Report(val done: Boolean, val text: String)

    fun plan(done: SingleDone): List<Step> = when (done) {
        is SingleDone.Converted ->
            if (done.fate == JpgFate.TRASH && done.storesOnHeic) {
                listOf(Step.RestoreJpg(done.change.oldId), Step.ReverseRemap(done.change.reversed()), Step.DeleteNew(done.change.newId, done.change.oldId))
            } else {
                // Kept (or Trash was declined): the stores never left the JPG, so only the HEIC goes.
                listOf(Step.DeleteNew(done.change.newId, done.change.oldId))
            }
        is SingleDone.CompressedCopy -> listOf(Step.DeleteNew(done.copyId))
        is SingleDone.CompressedReplace -> listOf(Step.PutOriginalBack(done.itemId))
    }

    fun plan(dones: List<SingleDone>): Plan = Plan(dones.map(::plan))

    /** The JPGs that are in Trash right now among the restore steps of [plan]: what one request must bring back. */
    fun toRestore(plan: Plan, port: Port): List<Long> =
        plan.units.flatten().filterIsInstance<Step.RestoreJpg>().map { it.id }.distinct().filter { port.inTrash(it) == true }

    suspend fun run(steps: List<Step>, port: Port, asked: Set<Long> = emptySet()): Report {
        var restored = false
        var withLater = false
        for (step in steps) {
            when (step) {
                is Step.RestoreJpg -> when (port.inTrash(step.id)) {
                    // Out of Trash: brought back by the one request for all photos, or it never went (the dialog was not answered, or declined).
                    false -> if (step.id in asked) restored = true
                    null -> return Report(false, NOT_BACK)
                    true -> {
                        // One request already asked for every photo of the plan: a "no" to it is not asked again for each.
                        if (step.id !in asked) port.restoreAll(listOf(step.id))
                        if (port.inTrash(step.id) != false) return Report(false, NOT_BACK)
                        restored = true
                    }
                }
                // A store that kept the HEIC's id would lose its data with the HEIC: the HEIC stays until it is put right.
                is Step.ReverseRemap -> if (!port.reverseRemap(step.change)) return Report(false, NOT_MOVED_BACK)
                is Step.DeleteNew -> {
                    if (step.jpg != null && port.inTrash(step.jpg) != false) return Report(false, if (port.inTrash(step.jpg) == true) NOT_BACK else JPG_NOT_THERE)
                    if (!port.delete(step.id)) return Report(false, NOT_DELETED)
                }
                is Step.PutOriginalBack -> when (port.putOriginalBack(step.id)) {
                    PutBack.FAILED -> return Report(false, NOT_PUT_BACK)
                    PutBack.SAVED_AS_COPY -> return Report(false, SAVED_AS_COPY)
                    PutBack.DONE_WITH_LATER -> withLater = true
                    PutBack.DONE -> Unit
                }
            }
        }
        val text = when {
            restored -> UNDONE_TRASHED
            steps.any { it is Step.PutOriginalBack } -> if (withLater) UNDONE_REPLACE_ALL else UNDONE_REPLACE
            else -> UNDONE_DELETED
        }
        return Report(true, text)
    }

    /**
     * Every photo's steps, one photo after another; a photo that fails does not stop the next. The JPGs that are in Trash come
     * back in one request first (one dialog, one wait), then each photo is settled on what the library says now.
     */
    suspend fun run(plan: Plan, port: Port): Report {
        val trashed = toRestore(plan, port)
        if (trashed.isNotEmpty()) port.restoreAll(trashed)
        val reports = plan.units.map { run(it, port, trashed.toSet()) }
        val failed = reports.firstOrNull { !it.done }
        return when {
            failed != null -> Report(false, failed.text)
            reports.size == 1 -> reports.first()
            else -> Report(true, "Undone for ${reports.size} photos.")
        }
    }
}

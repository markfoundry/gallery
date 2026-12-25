package com.markfoundry.gallery.convert

/** What a single conversion or compression made, as much as Undo needs to take it back. */
sealed interface SingleDone {
    /** [trashed]: the JPG really is in Trash (and the stores moved to the HEIC). */
    data class Converted(val change: IdChange, val fate: JpgFate, val trashed: Boolean) : SingleDone

    data class CompressedCopy(val copyId: Long) : SingleDone

    data class CompressedReplace(val itemId: Long) : SingleDone
}

/**
 * Undo of a single run, as steps in a safe order: the JPG comes back from Trash and is confirmed there before the stores
 * go back to it and the HEIC is deleted, so there is always one picture. A step that fails stops that photo's undo.
 */
object SingleUndo {
    const val UNDONE_DELETED = "Undone. The new file is deleted."
    const val UNDONE_TRASHED = "Undone. The JPG is back and the HEIC is deleted."
    const val UNDONE_REPLACE = "Undone. The original is back."
    const val NOT_BACK = "Could not bring the JPG back from Trash. The HEIC stays."
    const val NOT_MOVED_BACK = "The JPG is back, but its tags or albums could not move back to it, so the HEIC stays."
    const val NOT_DELETED = "Could not delete the new file."
    const val NOT_PUT_BACK = "Could not put the original back."

    sealed interface Step {
        data class RestoreJpg(val id: Long) : Step

        data class ReverseRemap(val change: IdChange) : Step

        data class DeleteNew(val id: Long) : Step

        data class PutOriginalBack(val id: Long) : Step
    }

    /** One list of steps per photo. */
    class Plan(val units: List<List<Step>>)

    interface Port {
        /** The JPG is out of Trash and the library says so. */
        suspend fun restoreJpg(id: Long): Boolean

        /** Moves the stores back to the JPG's id (and flushes them to disk); false when a store did not take it back. */
        fun reverseRemap(change: IdChange): Boolean

        /** Deletes a file the app made; true when it is gone. */
        fun delete(id: Long): Boolean

        suspend fun putOriginalBack(id: Long): Boolean
    }

    class Report(val done: Boolean, val text: String)

    fun plan(done: SingleDone): List<Step> = when (done) {
        is SingleDone.Converted ->
            if (done.fate == JpgFate.TRASH && done.trashed) {
                listOf(Step.RestoreJpg(done.change.oldId), Step.ReverseRemap(done.change.reversed()), Step.DeleteNew(done.change.newId))
            } else {
                // Kept (or Trash was declined): nothing moved, so only the HEIC goes.
                listOf(Step.DeleteNew(done.change.newId))
            }
        is SingleDone.CompressedCopy -> listOf(Step.DeleteNew(done.copyId))
        is SingleDone.CompressedReplace -> listOf(Step.PutOriginalBack(done.itemId))
    }

    fun plan(dones: List<SingleDone>): Plan = Plan(dones.map(::plan))

    suspend fun run(steps: List<Step>, port: Port): Report {
        for (step in steps) {
            when (step) {
                is Step.RestoreJpg -> if (!port.restoreJpg(step.id)) return Report(false, NOT_BACK)
                // A store that kept the HEIC's id would lose its data with the HEIC: the HEIC stays until it is put right.
                is Step.ReverseRemap -> if (!port.reverseRemap(step.change)) return Report(false, NOT_MOVED_BACK)
                is Step.DeleteNew -> if (!port.delete(step.id)) return Report(false, NOT_DELETED)
                is Step.PutOriginalBack -> if (!port.putOriginalBack(step.id)) return Report(false, NOT_PUT_BACK)
            }
        }
        val text = when {
            steps.any { it is Step.RestoreJpg } -> UNDONE_TRASHED
            steps.any { it is Step.PutOriginalBack } -> UNDONE_REPLACE
            else -> UNDONE_DELETED
        }
        return Report(true, text)
    }

    /** Every photo's steps, one photo after another; a photo that fails does not stop the next. */
    suspend fun run(plan: Plan, port: Port): Report {
        val reports = plan.units.map { run(it, port) }
        val failed = reports.firstOrNull { !it.done }
        return when {
            failed != null -> Report(false, failed.text)
            reports.size == 1 -> reports.first()
            else -> Report(true, "Undone for ${reports.size} photos.")
        }
    }
}

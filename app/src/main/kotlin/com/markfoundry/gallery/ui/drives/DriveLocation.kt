package com.markfoundry.gallery.ui.drives

/** One folder on the way down: its document id (what the provider lists by) and its name (what the screen shows). */
data class DriveStep(val docId: String, val name: String)

/**
 * Where the browser is: a granted [tree] and the folders entered below its root. Kept as a flat list of strings so the
 * screen saves it across a rotation or a process kill ([flat], [of]). Pure Kotlin.
 */
data class DriveLocation(val tree: String, val steps: List<DriveStep> = emptyList()) {
    val atRoot: Boolean get() = steps.isEmpty()

    /** The folder being listed: the last step, or the tree's root ([rootDocId]). */
    fun docId(rootDocId: String): String = steps.lastOrNull()?.docId ?: rootDocId

    /** The name of the folder being listed: the drive's own at its root. */
    fun title(driveName: String): String = steps.lastOrNull()?.name ?: driveName

    /** "My card / DCIM / Camera". */
    fun path(driveName: String): String = (listOf(driveName) + steps.map { it.name }).joinToString(" / ")

    fun into(docId: String, name: String): DriveLocation = copy(steps = steps + DriveStep(docId, name))

    fun up(): DriveLocation = if (atRoot) this else copy(steps = steps.dropLast(1))

    /** The tree, then each step's id and name. */
    fun flat(): List<String> = listOf(tree) + steps.flatMap { listOf(it.docId, it.name) }

    companion object {
        /** The location [flat] saved; null for nothing. A half step at the end is dropped. */
        fun of(flat: List<String>): DriveLocation? {
            val tree = flat.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return null
            val steps = flat.drop(1).chunked(2).filter { it.size == 2 }.map { DriveStep(it[0], it[1]) }
            return DriveLocation(tree, steps)
        }
    }
}

package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.data.drive.TreeIds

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
        /**
         * The folder [relativeFolder] ("2026/12", below the tree's root; empty for the root itself) of [tree]. Only the system's storage
         * provider puts the path in its document ids ("1234-ABCD:Backup/2026/12"); for any other provider, or an id that cannot be read,
         * the drive's root is the place, never a guess at an id.
         */
        fun inside(tree: String, relativeFolder: String): DriveLocation {
            val root = TreeIds.treeDocumentId(tree)
            if (root == null || TreeIds.authority(tree) != TreeIds.EXTERNAL_STORAGE) return DriveLocation(tree)
            var id: String = root
            val steps = relativeFolder.split('/').filter { it.isNotEmpty() }.map { name ->
                // A tree at the root of a volume has the id "1234-ABCD:", whose children are "1234-ABCD:DCIM", with no slash between.
                id = if (id.endsWith(":") || id.endsWith("/")) id + name else "$id/$name"
                DriveStep(id, name)
            }
            return DriveLocation(tree, steps)
        }

        /** The location [flat] saved; null for nothing. A half step at the end is dropped. */
        fun of(flat: List<String>): DriveLocation? {
            val tree = flat.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return null
            val steps = flat.drop(1).chunked(2).filter { it.size == 2 }.map { DriveStep(it[0], it[1]) }
            return DriveLocation(tree, steps)
        }
    }
}

/** Where the Drives screen is asked to open: a [tree] and a folder below its root ([DriveLocation.inside]). */
data class DriveStart(val tree: String, val folder: String) {
    /** For a place to keep it across a recreated entry (a nav entry's saved state holds strings). */
    fun flat(): ArrayList<String> = arrayListOf(tree, folder)

    companion object {
        fun of(flat: List<String>?): DriveStart? = flat?.takeIf { it.size == 2 && it[0].isNotEmpty() }?.let { DriveStart(it[0], it[1]) }
    }
}

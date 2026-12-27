package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.domain.BackupSelection

/** The folder sheet's choice, kept as the engine wants it: null is "every backed-up folder", else the folders that are ticked. */
object FolderPicks {
    private fun norm(key: String) = BackupSelection.normal(key)

    /** The normalised keys that are ticked now. */
    fun ticked(all: List<FolderChoice>, chosen: Set<String>?): Set<String> =
        if (chosen == null) all.mapTo(HashSet()) { norm(it.key) } else chosen.mapTo(HashSet(), ::norm)

    fun isOn(all: List<FolderChoice>, chosen: Set<String>?, key: String): Boolean = norm(key) in ticked(all, chosen)

    /** How many of [all] are ticked. A folder that is no longer backed up is not counted. */
    fun count(all: List<FolderChoice>, chosen: Set<String>?): Int = ticked(all, chosen).let { on -> all.count { norm(it.key) in on } }

    /** The choice after one tap on [key]: every folder ticked is "all" (null) again. */
    fun toggle(all: List<FolderChoice>, chosen: Set<String>?, key: String): Set<String>? {
        val now = ticked(all, chosen).toMutableSet()
        val k = norm(key)
        if (!now.add(k)) now.remove(k)
        return if (all.all { norm(it.key) in now }) null else all.filter { norm(it.key) in now }.mapTo(LinkedHashSet()) { it.key }
    }
}

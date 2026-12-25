package com.markfoundry.gallery.data

import java.io.File

/**
 * What happens to a `tags.db` that cannot be opened because it is damaged, with plain files only (so the JVM tests run
 * it on real files; Android's helper calls it from its error handler).
 */
object TagFiles {
    /**
     * Moves [db] and its journal files aside under the first backup name ([TagsSql.BACKUP_SUFFIXES]) that nothing uses, and
     * returns the name; null when every name is used or the move failed, and then the file is left exactly where it is.
     * Never deletes anything and never writes over a backup: the file holds the user's work.
     */
    fun keepAside(db: File): String? {
        val suffix = TagsSql.backupSuffix { name -> File(db.path + name).exists() || TagsSql.SIDECARS.any { File(db.path + name + it).exists() } } ?: return null
        if (!db.renameTo(File(db.path + suffix))) return null
        // Its journal files describe the damaged file: they go with it, and must not meet the new one.
        for (extra in TagsSql.SIDECARS) File(db.path + extra).takeIf { it.exists() }?.renameTo(File(db.path + suffix + extra))
        return suffix
    }
}

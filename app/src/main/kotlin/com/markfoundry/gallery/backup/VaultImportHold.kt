package com.markfoundry.gallery.backup

import android.content.Context
import java.io.File

/**
 * While photos are being added to the Vault the originals stay in the library, in the clear, until their move to Trash is
 * confirmed. A cancelled Trash dialog leaves them there, with the Vault's import journal on disk. A backup must not copy
 * them: the copy would sit on a drive unencrypted. So a run waits while that journal file exists.
 *
 * The check is the file's existence alone: no key, so it works when the Vault is locked, and a worker can ask. It also
 * covers what a list of ids could not: an import that starts in the middle of a run is seen by the run
 * ([BackupControl.hold]), which stops at the next chunk.
 */
object VaultImportHold {
    /** The Vault's own file name (VaultTest checks it against a real journal). */
    const val JOURNAL = "import.journal"

    fun dir(context: Context): File = File(context.noBackupFilesDir, "vault")

    fun isOpen(vaultDir: File): Boolean = File(vaultDir, JOURNAL).isFile

    fun isOpen(context: Context): Boolean = isOpen(dir(context))

    /** For [BackupControl.hold]: looks at the file at most once per [everyMs], not at every chunk. Asked from every upload of a run at once. */
    fun watcher(vaultDir: File, everyMs: Long = 1_000, now: () -> Long = System::currentTimeMillis): () -> Boolean =
        watcher(everyMs, now) { isOpen(vaultDir) }

    internal fun watcher(everyMs: Long, now: () -> Long, isOpen: () -> Boolean): () -> Boolean {
        val lock = Any()
        var lastLook = Long.MIN_VALUE
        var held = false
        return {
            synchronized(lock) {
                val t = now()
                if (lastLook == Long.MIN_VALUE || t < lastLook || t - lastLook >= everyMs) {
                    lastLook = t
                    held = isOpen()
                }
                held
            }
        }
    }
}

package com.markfoundry.gallery.vault

import java.io.InputStream
import java.io.IOException
import java.io.OutputStream

/** Writes new items into the photo library (MediaStore in the app). */
fun interface LibraryWriter {
    fun begin(item: VaultItem): LibraryWrite
}

/** One library item being written; hidden from other apps until [publish]. */
interface LibraryWrite {
    /** The plain bytes go here; closing the stream must fsync. */
    fun open(): OutputStream

    fun readBack(): InputStream

    /**
     * Shows the item in the library. Must throw (for example [NotPublishedException]) unless it really became visible:
     * [moveOut] deletes the vault copy after a normal return.
     */
    fun publish()

    /** Removes the unfinished item. */
    fun discard()
}

/** [LibraryWrite.publish] did not show the item: MediaStore changed no row (the row went away, access was lost) or refused. */
class NotPublishedException(name: String) : IOException("$name did not become visible in the library")

data class MoveOutResult(val moved: Int, val failed: List<String>, val stopped: Boolean = false)

/**
 * "Move out of Vault": for each item, write a hidden library copy, read it back and compare hashes,
 * publish it, and only then delete the vault copy. A failure keeps the item in the vault; a crash between
 * publishing and deleting leaves it in both places, never in neither.
 *
 * With [keepInVault] ("Export a copy") the same verified copy goes to the library and the vault copy stays.
 */
fun moveOut(
    store: VaultStore,
    items: List<VaultItem>,
    writer: LibraryWriter,
    shouldStop: () -> Boolean = { false },
    keepInVault: Boolean = false,
): MoveOutResult {
    var moved = 0
    val failed = ArrayList<String>()
    for (item in items) {
        // Locked mid-way: stop here; what was not moved stays in the vault.
        if (shouldStop() || !store.isOpen) return MoveOutResult(moved, failed, stopped = true)
        val write = try {
            writer.begin(item)
        } catch (_: Exception) {
            failed += item.name
            continue
        }
        try {
            val sha = write.open().use { out ->
                store.openMedia(item.uuid).use { input ->
                    val md = sha256()
                    val buf = ByteArray(COPY_BUFFER)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                    md.digest().toHex()
                }
            }
            if (sha != item.sha256) throw IOException("vault copy does not match its hash")
            if (write.readBack().use { sha256Hex(it) } != item.sha256) throw IOException("library copy does not match")
            write.publish()
        } catch (_: Exception) {
            runCatching { write.discard() }
            failed += item.name
            continue
        }
        if (!keepInVault) {
            try {
                store.remove(listOf(item.uuid))
            } catch (_: VaultLockedException) {
                // Locked during the removal: the item left the vault once its .meta is gone, else it is in both places.
                return MoveOutResult(if (store.hasMeta(item.uuid)) moved else moved + 1, failed, stopped = true)
            }
        }
        moved++
    }
    return MoveOutResult(moved, failed)
}

/**
 * Where a moved-out item goes: its old folder when MediaStore accepts that folder for the type, else
 * `Pictures/Restored/` (or `Movies/Restored/`).
 */
fun restorePath(item: VaultItem): String {
    val allowed = if (item.isVideo) listOf("DCIM/", "Movies/", "Pictures/") else listOf("DCIM/", "Pictures/")
    val path = item.relativePath.trimStart('/').let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }
    return if (allowed.any { path.startsWith(it) }) path else if (item.isVideo) "Movies/Restored/" else "Pictures/Restored/"
}

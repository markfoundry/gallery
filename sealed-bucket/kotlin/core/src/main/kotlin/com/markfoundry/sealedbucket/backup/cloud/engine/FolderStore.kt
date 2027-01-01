package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.ffi.HostException
import com.markfoundry.sealedbucket.ffi.StoreEntry
import com.markfoundry.sealedbucket.ffi.StorePort
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * One folder of the device as the engine's `Store` (`Host.keep` or `Host.cache`). Names are flat or `dir/name` under [root], never
 * absolute and never `..`; one that is refused is [HostException.Failed] (or null from [locate]).
 *
 * [replace] is whole, atomic and durable once it returns (the port's contract, Kotlin's `writeSynced`): the bytes are written to a file in
 * [TEMP], synced, then renamed over the name, so a reader or a crash sees the old bytes or the new ones. [TEMP] is never listed, and a
 * store built over the folder deletes what a kill left there: files older than [STALE_MS] (a younger one can be another store's write in
 * flight, as two stores over one folder are allowed). [append] is durable once it returns too (the port's contract): one call is written
 * and synced before it answers, since the restore queue's steps and the journal rely on an answered append. A full disk is
 * [HostException.Full]. [sync] puts an open file's bytes on the disk (a test watches it).
 */
internal class FolderStore(private val root: File, private val sync: (FileDescriptor) -> Unit = FileDescriptor::sync) : StorePort {
    init {
        try {
            val stale = System.currentTimeMillis() - STALE_MS
            File(root, TEMP).listFiles()?.forEach { if (it.lastModified() < stale) it.delete() }
        } catch (_: SecurityException) {
            // Left for the next store: a leftover is never read or listed.
        }
    }

    override fun read(name: String): ByteArray? = io {
        val file = fileOf(name)
        if (file.isFile) file.readBytes() else null
    }

    override fun readRange(name: String, offset: Long, len: Long): ByteArray? = io {
        val file = fileOf(name)
        if (!file.isFile) return@io null
        RandomAccessFile(file, "r").use { f ->
            val start = offset.coerceIn(0, f.length())
            val count = minOf(len.coerceAtLeast(0), f.length() - start, Int.MAX_VALUE.toLong()).toInt()
            ByteArray(count).also { out ->
                f.seek(start)
                f.readFully(out)
            }
        }
    }

    override fun replace(name: String, bytes: ByteArray) = io {
        val file = fileOf(name)
        val temp = File(File(root, TEMP).also { it.mkdirs() }, UUID.randomUUID().toString())
        try {
            FileOutputStream(temp).use {
                it.write(bytes)
                sync(it.fd)
            }
            file.parentFile?.mkdirs()
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                throw IOException("the folder cannot rename atomically")
            }
            Unit
        } finally {
            temp.delete()
        }
    }

    override fun append(name: String, bytes: ByteArray) = io {
        val file = fileOf(name)
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use {
            it.write(bytes)
            sync(it.fd)
        }
    }

    override fun delete(name: String) = io {
        Files.deleteIfExists(fileOf(name).toPath())
        Unit
    }

    /** Every file whose name starts with [prefix], walked from the deepest folder the prefix names. */
    override fun list(prefix: String): List<StoreEntry> = io {
        val folder = prefix.substringBeforeLast('/', "")
        val start = if (folder.isEmpty()) root else fileOf(folder)
        if (!start.isDirectory) return@io emptyList()
        val temp = File(root, TEMP)
        start.walkTopDown().onEnter { it != temp }.filter { it.isFile }
            .map { it.relativeTo(root).invariantSeparatorsPath to it }
            .filter { (n, _) -> n.startsWith(prefix) }
            .map { (n, f) -> StoreEntry(n, f.length(), f.lastModified()) }
            .toList()
    }

    /** A name that is not there is left alone. */
    override fun touch(name: String) = io {
        val file = fileOf(name)
        if (file.isFile) file.setLastModified(System.currentTimeMillis())
        Unit
    }

    override fun freeBytes(): Long = try {
        root.usableSpace
    } catch (_: Throwable) {
        0
    }

    /** The file's canonical path, the same for every store over this folder (the restore queue's lock is keyed on it); null for a refused name. */
    override fun locate(name: String): String? = try {
        fileOf(name).canonicalPath
    } catch (_: Throwable) {
        null
    }

    private fun fileOf(name: String): File {
        val parts = name.split('/')
        if (name.isEmpty() || name.startsWith("/") || '\\' in name || parts.any { it.isEmpty() || it == "." || it == ".." } || parts.first() == TEMP) {
            throw HostException.Failed("a name outside the store")
        }
        return File(root, name)
    }

    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (e: HostException) {
        throw e
    } catch (e: IOException) {
        throw if (full(e)) HostException.Full() else HostException.Failed(e.javaClass.simpleName)
    } catch (e: SecurityException) {
        throw HostException.Failed(e.javaClass.simpleName)
    }

    private fun full(e: IOException): Boolean = e.message?.let { "ENOSPC" in it || "No space left" in it } == true

    private companion object {
        /** Where [replace] writes before the rename: in the store, so the rename stays on one file system. */
        const val TEMP = ".store-temp"

        /** Far longer than any one write takes. */
        const val STALE_MS = 60 * 60_000L
    }
}

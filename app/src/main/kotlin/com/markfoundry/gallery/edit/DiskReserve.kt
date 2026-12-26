package com.markfoundry.gallery.edit

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor
import java.io.IOException
import java.io.RandomAccessFile

/** `posix_fallocate` refused with [errno] (the numbers of the platform's `OsConstants`). */
internal class FallocateError(val errno: Int, cause: Throwable? = null) : Exception("posix_fallocate failed, errno $errno", cause)

private fun posixFallocate(fd: FileDescriptor, bytes: Long) {
    try {
        Os.posix_fallocate(fd, 0L, bytes)
    } catch (e: ErrnoException) {
        throw FallocateError(e.errno, e)
    }
}

/** The two answers that mean "this file system cannot reserve space" (not a failure of this disk): the file then stays sparse, as before. */
private val CANNOT_RESERVE by lazy { setOf(OsConstants.EOPNOTSUPP, OsConstants.ENOSYS) }

/**
 * Sets the temp file's blocks aside so a full disk fails here as an IOException (the save says it could not save) and not as a
 * SIGBUS on the first write into a mapped page. Only a file system that cannot reserve at all ([cannotReserve]) is let through; every other
 * refusal (no room, over quota, an I/O error, a file too big) is an IOException, because the sparse file would then crash the app on write.
 */
internal fun reserveOnDisk(
    file: RandomAccessFile,
    bytes: Long,
    fallocate: (FileDescriptor, Long) -> Unit = ::posixFallocate,
    cannotReserve: Set<Int> = CANNOT_RESERVE,
) {
    try {
        fallocate(file.fd, bytes)
    } catch (e: FallocateError) {
        if (e.errno !in cannotReserve) throw IOException("SpillRaster: no room for $bytes bytes (errno ${e.errno})", e)
    }
}

package com.markfoundry.gallery.edit

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The temp file of a big photo must be backed by real blocks, or a full disk is a SIGBUS (an app crash) on the first write. */
class DiskReserveTest {
    // The Linux numbers; the real set comes from OsConstants on the phone.
    private val enospc = 28
    private val eio = 5
    private val efbig = 27
    private val eopnotsupp = 95
    private val enosys = 38
    private val cannotReserve = setOf(eopnotsupp, enosys)

    private fun withFile(block: (RandomAccessFile) -> Unit) {
        val dir = Files.createTempDirectory("reserve").toFile()
        try {
            RandomAccessFile(File(dir, "s.px"), "rw").use(block)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun refusedWith(errno: Int, bytes: Long = 4096) = withFile { raf ->
        reserveOnDisk(raf, bytes, fallocate = { _, _ -> throw FallocateError(errno) }, cannotReserve = cannotReserve)
    }

    @Test
    fun theWholeFileIsAskedFor() = withFile { raf ->
        var asked = -1L
        reserveOnDisk(raf, 12_345L, fallocate = { _, n -> asked = n }, cannotReserve = cannotReserve)
        assertEquals(12_345L, asked)
    }

    @Test
    fun noRoomAndEveryOtherRealRefusalIsAnIoException() {
        for (errno in listOf(enospc, eio, efbig, 122 /* EDQUOT */)) {
            try {
                refusedWith(errno)
                fail("errno $errno must stop the save")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("errno $errno"))
            }
        }
    }

    @Test
    fun aFileSystemThatCannotReserveAtAllLeavesTheFileSparseAsBefore() {
        refusedWith(eopnotsupp)
        refusedWith(enosys)
    }
}

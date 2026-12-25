package com.markfoundry.gallery.data

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is done to a damaged tags.db, on real files: moved aside under a free name, never deleted, never over a backup. */
class TagFilesTest {
    private fun dir() = kotlin.io.path.createTempDirectory("tag-files").toFile()

    @Test
    fun aDamagedFileAndItsJournalFilesAreKeptUnderTheFirstFreeName() {
        val d = dir()
        try {
            val db = File(d, "tags.db").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            File(d, "tags.db-journal").writeBytes(byteArrayOf(9))
            assertEquals(".bak", TagFiles.keepAside(db))
            assertFalse(db.exists())
            assertArrayEquals(byteArrayOf(1, 2, 3), File(d, "tags.db.bak").readBytes())
            assertArrayEquals(byteArrayOf(9), File(d, "tags.db.bak-journal").readBytes())
            assertFalse(File(d, "tags.db-journal").exists())
            // The next one goes beside it, never over it.
            db.writeBytes(byteArrayOf(4, 5))
            assertEquals(".bak2", TagFiles.keepAside(db))
            assertArrayEquals(byteArrayOf(1, 2, 3), File(d, "tags.db.bak").readBytes())
            assertArrayEquals(byteArrayOf(4, 5), File(d, "tags.db.bak2").readBytes())
        } finally {
            d.deleteRecursively()
        }
    }

    @Test
    fun keepingAFileAsideLeavesAMarkerThatStaysUntilItIsClearedAndNothingElseDoes() {
        val d = dir()
        try {
            val db = File(d, "tags.db").apply { writeBytes(byteArrayOf(1)) }
            assertFalse(TagFiles.hasMarker(db))
            assertEquals(".bak", TagFiles.keepAside(db))
            assertTrue(File(d, "tags.db.kept").exists())
            assertTrue("a restart finds it even though nothing else remembers", TagFiles.hasMarker(db))
            assertTrue("asking does not use it up", TagFiles.hasMarker(db))
            TagFiles.clearMarker(db)
            assertFalse("only clearing it does", TagFiles.hasMarker(db))
            TagFiles.clearMarker(db)
            // A file that could not be kept leaves no marker: nothing happened to it.
            val full = File(d, "full.db").apply { writeBytes(byteArrayOf(1)) }
            for (suffix in TagsSql.BACKUP_SUFFIXES) File(d, "full.db$suffix").writeBytes(byteArrayOf(2))
            assertNull(TagFiles.keepAside(full))
            assertFalse(File(d, "full.db.kept").exists())
        } finally {
            d.deleteRecursively()
        }
    }

    @Test
    fun aNameWhoseJournalFileIsStillThereIsNotReused() {
        val d = dir()
        try {
            val db = File(d, "tags.db").apply { writeBytes(byteArrayOf(1)) }
            File(d, "tags.db.bak-wal").writeBytes(byteArrayOf(7))
            assertEquals(".bak2", TagFiles.keepAside(db))
            assertArrayEquals(byteArrayOf(7), File(d, "tags.db.bak-wal").readBytes())
        } finally {
            d.deleteRecursively()
        }
    }

    @Test
    fun whenEveryNameIsTakenTheFileStaysWhereItIsAndNothingIsDeleted() {
        val d = dir()
        try {
            val db = File(d, "tags.db").apply { writeBytes(byteArrayOf(1, 1)) }
            for (suffix in TagsSql.BACKUP_SUFFIXES) File(d, "tags.db$suffix").writeBytes(byteArrayOf(2))
            assertNull(TagFiles.keepAside(db))
            assertArrayEquals(byteArrayOf(1, 1), db.readBytes())
            for (suffix in TagsSql.BACKUP_SUFFIXES) assertArrayEquals(byteArrayOf(2), File(d, "tags.db$suffix").readBytes())
            assertTrue(d.listFiles()!!.size == 1 + TagsSql.BACKUP_SUFFIXES.size)
        } finally {
            d.deleteRecursively()
        }
    }
}

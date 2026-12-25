package com.markfoundry.gallery.vault

import com.markfoundry.gallery.vault.android.LibraryLeftovers
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryLeftoversTest {
    private val root = Files.createTempDirectory("leftovers").toFile()

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun files(dir: String, vararg names: String): File = File(root, dir).apply {
        mkdirs()
        for (n in names) File(this, n).writeText("plain")
    }

    @Test
    fun theCacheCopiesOfMovedItemsGoAndNothingElse() {
        // MediaActions names share copies "<id>-<name>", the viewer names Motion Photo clips "<id>-<modified>.mp4".
        val share = files("share", "12-IMG_12.jpg", "123-IMG_123.jpg", "7-IMG_7.jpg")
        val motion = files("motion", "12-1700000000.mp4", "1-1700000000.mp4")
        val deleted = LibraryLeftovers.deleteCached(listOf(share, motion, File(root, "missing")), setOf(12L, 1L))
        assertEquals(3, deleted)
        assertEquals(setOf("123-IMG_123.jpg", "7-IMG_7.jpg"), share.list()!!.toSet())
        assertEquals(emptySet<String>(), motion.list()!!.toSet())
    }

    @Test
    fun aCutOutsShareFolderGoesWithItsFile() {
        // "Cut out subject" writes cache/share/<id>-<stamp>/<name>.png; a folder of another photo stays.
        val share = files("share", "9-IMG_9.jpg")
        File(share, "12-1700000000000").apply { mkdirs() }.also { File(it, "IMG_12_cutout.png").writeText("plain") }
        File(share, "13-1700000000001").apply { mkdirs() }.also { File(it, "IMG_13_cutout.png").writeText("plain") }
        assertEquals(1, LibraryLeftovers.deleteCached(listOf(share), setOf(12L)))
        assertEquals(setOf("9-IMG_9.jpg", "13-1700000000001"), share.list()!!.toSet())
        assertEquals(1, File(share, "13-1700000000001").list()!!.size)
    }

    @Test
    fun nothingIsDeletedForNoIds() {
        val share = files("share", "12-IMG_12.jpg")
        assertEquals(0, LibraryLeftovers.deleteCached(listOf(share), emptySet()))
        assertEquals(1, share.list()!!.size)
    }
}

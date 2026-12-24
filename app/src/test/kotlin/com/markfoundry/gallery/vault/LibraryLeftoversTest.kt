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
    fun nothingIsDeletedForNoIds() {
        val share = files("share", "12-IMG_12.jpg")
        assertEquals(0, LibraryLeftovers.deleteCached(listOf(share), emptySet()))
        assertEquals(1, share.list()!!.size)
    }
}

package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deleting from the cloud is built in the package and **not reachable from this app** until its screens ship: no source of the app outside its tests (the
 * debug source set included) and no build file names the writer, its request or its entry point, and none opts in to the package's own API, without
 * which the entry point does not compile. The round that adds the screens removes the names it then uses from this list, on purpose.
 */
class NoDeleteFromCloudYetTest {
    private val names = listOf("Removals", "RemovalMode", "RemovalsOpen", "RemovalQueue", "RemovalState", "RemovalSettled", "BucketPurge", "PurgeBucket", ".removals(", ".bury(", ".flushRemoval(", "SealedBucketInternal")

    private fun shipped(): List<File> {
        val sets = File("src").listFiles { f -> f.isDirectory && !f.name.startsWith("test") && !f.name.startsWith("androidTest") }!!.toList()
        assertTrue("main and debug are read", sets.map { it.name }.containsAll(listOf("main", "debug")))
        return sets.flatMap { s -> s.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "kts", "xml") }.toList() } + File("build.gradle.kts")
    }

    @Test
    fun nothingThatShipsCanAskForADeletion() {
        val files = shipped()
        assertTrue("the scan reads the app", files.size > 200 && files.any { it.name == "BackupWorker.kt" })
        val found = files.flatMap { f -> f.readText().let { text -> names.filter { it in text }.map { "${f.path}: $it" } } }
        assertEquals("Delete from cloud is not wired to this app yet (see the class comment)", emptyList<String>(), found)
    }
}

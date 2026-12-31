package com.markfoundry.gallery.backup.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The package marks what only its own modules may use with [SealedBucketInternal]. An opt-in has to name the marker (`@OptIn(...)`,
 * `-opt-in=...` or `optIn(...)`), so the app must not name it anywhere: not in a source file (main or debug) and not in a build file
 * of the app or the root. Then the marker keeps meaning "not for a host app".
 *
 * The one exception is "Delete from cloud": the package's writer of deletions is held back, and the app reaches it through two files and no
 * other ([entryPoints]; `DeleteFromCloudEntryPointsTest` says what each may do with it). Each opts in once, for its whole file, and names
 * the marker nowhere else. No build file is excepted.
 */
class OptInGuardTest {
    private val marker = "SealedBucketInternal"
    private val roots = listOf(File("src/main"), File("src/debug"))

    /** By whole path, so a file of the same name elsewhere is not excepted: the same two as `DeleteFromCloudEntryPointsTest`. */
    private val entryPoints = setOf("PhoneCloudDeletes.kt", "CloudDeleteWorker.kt").map { "src/main/kotlin/com/markfoundry/gallery/backup/cloud/removal/$it" }.toSet()

    private fun codeFiles(): List<File> = roots.filter { it.isDirectory }.flatMap { r ->
        r.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
    }

    private fun buildFiles(): List<File> =
        listOf("build.gradle.kts", "../build.gradle.kts", "../settings.gradle.kts", "../gradle.properties").map { File(it) }.filter { it.isFile } +
            File("../buildSrc").walkTopDown().filter { it.isFile && it.extension == "kts" || it.name == "gradle.properties" }.toList()

    private fun naming(files: List<File>): List<String> =
        files.flatMap { f -> f.readLines().mapIndexedNotNull { i, line -> if (marker in line) "${f.path}:${i + 1}" else null } }

    @Test
    fun noSourceFileOfTheAppNamesTheMarker() {
        val others = codeFiles().filter { it.invariantSeparatorsPath !in entryPoints }
        assertEquals("the app must not use or opt in to the package's internals", emptyList<String>(), naming(others))
    }

    @Test
    fun theTwoEntryPointsOfDeleteFromCloudAreThereAndOptInOnceForTheFile() {
        // A file that was renamed or moved would leave a name on the list that excepts nothing, and the next file of that name would be excepted unseen.
        val scanned = codeFiles().map { it.invariantSeparatorsPath }
        for (path in entryPoints) {
            assertEquals("$path is one of the files the guard reads", 1, scanned.count { it == path })
            val lines = File(path).readLines().filter { marker in it }.map { it.trim() }
            assertEquals(path, listOf("@file:OptIn($marker::class)", "import com.markfoundry.sealedbucket.backup.cloud.$marker"), lines)
        }
        // Nothing else in what ships names it: the two files are the whole of the app's opt-in.
        assertEquals(entryPoints, codeFiles().filter { marker in it.readText() }.map { it.invariantSeparatorsPath }.toSet())
    }

    @Test
    fun noBuildFileOfTheAppNamesTheMarker() {
        assertEquals("the app's build files must not opt in to the package's internals", emptyList<String>(), naming(buildFiles()))
    }

    @Test
    fun theGuardSeesTheFilesItScans() {
        // An empty scan would pass for the wrong reason.
        assertEquals(true, codeFiles().size > 100)
        assertEquals(true, buildFiles().any { it.path == "build.gradle.kts" })
    }
}

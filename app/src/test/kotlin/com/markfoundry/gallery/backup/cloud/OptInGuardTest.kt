package com.markfoundry.gallery.backup.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The package marks what only its own modules may use with [SealedBucketInternal]. An opt-in has to name the marker (`@OptIn(...)`,
 * `-opt-in=...` or `optIn(...)`), so the app must not name it anywhere: not in a source file (main or debug) and not in a build file
 * of the app or the root. Then the marker keeps meaning "not for a host app".
 */
class OptInGuardTest {
    private val marker = "SealedBucketInternal"
    private val roots = listOf(File("src/main"), File("src/debug"))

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
        assertEquals("the app must not use or opt in to the package's internals", emptyList<String>(), naming(codeFiles()))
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

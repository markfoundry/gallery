package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app and its documents name the publisher, `markfoundry`, and no person (owner decision 12-25, for the Play listing and the
 * About page). This scans every text file of the repository for the owner's name and GitHub handle, which are built from pieces here
 * so this file does not match itself. `LICENSE` is the one exception: its "Required Notice" line is part of the licence text the
 * licence asks everyone to keep, and the licence is not changed for the Play build.
 */
class NoPersonalNameTest {
    private val repo = File("..").canonicalFile
    // `.build` is SwiftPM's output and `target` is cargo's (sealed-bucket/rust/target): both ignored by git, and both write this machine's paths into it.
    private val skipDirs = setOf(".git", "build", ".build", "target", ".gradle", ".idea", "tmp", "node_modules")
    private val textExtensions = setOf("kt", "kts", "java", "xml", "md", "txt", "properties", "sh", "py", "yml", "yaml", "json", "html", "pro", "gradle", "css", "svg")
    private val names = Regex("(?i)\\b(" + "priy" + "anshu|" + "gar" + "g|" + "priy" + "ans-hu)\\b")

    /** file (relative to the repository) to why it may name a person. */
    private val allowed = mapOf(
        "LICENSE" to "the Required Notice line is part of the PolyForm licence text, which is not changed for the Play build",
        "sealed-bucket/LICENSE" to "the package's copy of the same licence, with the same Required Notice line",
        "local.properties" to "the SDK path of this machine, not committed",
    )

    private fun files() = repo.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && (it.extension in textExtensions || it.name in setOf("LICENSE", "NOTICE")) }

    @Test
    fun noFileNamesAPerson() {
        val hits = files().filter { it.relativeTo(repo).path !in allowed }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> names.containsMatchIn(l) }.map { (i, l) -> "${f.relativeTo(repo).path}:${i + 1}: ${l.trim().take(90)}" }
        }.toList()
        assertEquals("Write the publisher, markfoundry, not a person:", emptyList<String>(), hits)
    }

    @Test
    fun theAllowListIsNotStale() {
        for (path in allowed.keys.filter { File(repo, it).exists() && it != "local.properties" }) {
            assertTrue("$path no longer names a person: remove it from the allow-list", names.containsMatchIn(File(repo, path).readText()))
        }
    }

    @Test
    fun theScannerSeesWhatItShould() {
        assertTrue(names.containsMatchIn("Copyright (c) 2026 " + "Priy" + "anshu " + "Gar" + "g"))
        assertTrue(names.containsMatchIn("github.com/" + "Priy" + "ans-hu"))
        assertTrue(!names.containsMatchIn("Copyright (c) 2026 markfoundry"))
    }
}

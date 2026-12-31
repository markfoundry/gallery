package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Who in this app may delete from the cloud (sealed-bucket/spec/CLOUD_DELETE.md section 12.2, rule 1): **two files and no other**. The package's
 * writer, its request and its entry point, and the opt-in to the package's own API (without which none of them compiles), are named only by
 * `PhoneCloudDeletes.kt`, which saves a request a confirm sheet handed it, and `CloudDeleteWorker.kt`, which runs the writer as work. Every
 * other source that ships (the debug source set included) and the build file name none of them. Within the two, a request is made only by the
 * first and a run only by the second; the phone's entry point is made in one place, and its deleting calls are made only by the confirm sheets.
 * A rule that matches nothing in the file it allows fails too, so a rename cannot empty it.
 */
class DeleteFromCloudEntryPointsTest {
    private val writerNames = listOf("Removals", "RemovalMode", "RemovalsOpen", "RemovalQueue", "RemovalState", "RemovalSettled", "BucketPurge", "PurgeBucket", ".removals(", ".bury(", ".flushRemoval(", "SealedBucketInternal")
    private val entryPoints = setOf("PhoneCloudDeletes.kt", "CloudDeleteWorker.kt")

    private fun shipped(): List<File> {
        val sets = File("src").listFiles { f -> f.isDirectory && !f.name.startsWith("test") && !f.name.startsWith("androidTest") }!!.toList()
        assertTrue("main and debug are read", sets.map { it.name }.containsAll(listOf("main", "debug")))
        return sets.flatMap { s -> s.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "kts", "xml") }.toList() } + File("build.gradle.kts")
    }

    @Test
    fun onlyTheTwoEntryPointsNameTheWriter() {
        val files = shipped()
        assertTrue("the scan reads the app", files.size > 200 && files.any { it.name == "BackupWorker.kt" })
        val found = files.filter { it.name !in entryPoints }.flatMap { f -> f.readText().let { text -> writerNames.filter { it in text }.map { "${f.path}: $it" } } }
        assertEquals("only PhoneCloudDeletes.kt and CloudDeleteWorker.kt may name the writer of deletions", emptyList<String>(), found)
        // Each entry point is one file, under the app's own delete package: a second file of the same name elsewhere would pass the name check.
        for (name in entryPoints) assertEquals(name, listOf("src/main/kotlin/com/markfoundry/gallery/backup/cloud/removal/$name"), files.filter { it.name == name }.map { it.path })
    }

    /** What may be called, and the only files that may call it. */
    private val rules: Map<Regex, Pair<Set<String>, String>> = mapOf(
        Regex("""\.request\(.*RemovalMode""") to (setOf("PhoneCloudDeletes.kt") to "a request is saved only by the screens' entry point"),
        Regex("""\.removals\.run\(""") to (setOf("CloudDeleteWorker.kt") to "the writer runs only as the worker's work, never from a tap"),
        Regex("""(?<![A-Za-z])(?<!class )PhoneCloudDeletes\(""") to (setOf("CloudRoutes.kt") to "the entry point is made for the Cloud library's visit only"),
        Regex("""\bdeletes\.delete\(|\.eraseNow\(""") to (setOf("DeleteSheets.kt") to "a delete and an erase are asked only by a confirm sheet, after the typed count"),
        Regex("""(?<![A-Za-z])(?<!class )CloudDeleteWorker>""") to (setOf("CloudDeleteWorker.kt") to "the work is asked for by its own scheduler"),
    )

    @Test
    fun aRequestARunAndTheEntryPointAreEachMadeInOnePlace() {
        val sources = shipped().filter { it.extension == "kt" }.associate { it.name to it.readText() }
        for ((call, rule) in rules) {
            val (allowed, why) = rule
            val used = sources.filterValues { call.containsMatchIn(it) }.keys
            assertEquals("$why (${call.pattern})", allowed, used)
        }
    }

    @Test
    fun theRedButtonOfEachConfirmStepIsOffUntilTheCountIsTyped() {
        val sheets = File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/DeleteSheets.kt").readText()
        // Every call that deletes or erases sits in a RedButton's click, and each RedButton is enabled by its page's own rule.
        val buttons = Regex("""RedButton\(([^)]*\))""").findAll(sheets).map { it.groupValues[1] }.toList().filter { "label: String" !in it }
        assertEquals("the delete sheet and the erase step", 2, buttons.size)
        for (b in buttons) assertTrue(b, "enabled = page.mayConfirm(typed)" in b)
        assertEquals("no other button deletes or erases", 2, Regex("""deletes\.delete\(|deletes\.eraseNow\(""").findAll(sheets).count())
    }
}

package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Who may delete (spec/CLOUD_DELETE.md section 12.2): one function erases, one class writes a tombstone, and one function makes that class. This reads the
 * sources of every module of the package that ships (main and the fixtures, which a host's debug build holds), comments left out, and fails for a call from
 * anywhere else. A rule that matches nothing in the file it allows fails too, so a rename cannot empty it.
 */
class OneWriterOfDeletionsTest {
    private val modules = listOf("core", "transport-jdk", "rust-bridge")
    private val sets = listOf("main", "testFixtures")

    private fun sources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (m in modules) for (s in sets) {
            val root = File("../$m/src/$s")
            if (!root.isDirectory) continue
            root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "kts") }.forEach { out["$m/$s/" + it.name] = code(it.readText()) }
        }
        return out
    }

    /** [src] without block comments and without `//` comments that start a line or follow code with no string before them. */
    private fun code(src: String): String = src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { line ->
        val at = line.indexOf("//")
        if (at >= 0 && '"' !in line.substring(0, at)) line.substring(0, at) else line
    }

    /** What may be called, and the only files that may call it. */
    private val rules: Map<Regex, Pair<Set<String>, String>> = mapOf(
        Regex("""\.erase\(""") to (setOf("core/main/Purge.kt") to "only the purge erases an object"),
        Regex("""\.hide\(""") to (setOf("core/main/Purge.kt") to "only the purge hides a name"),
        Regex("""(?<![A-Za-z.])Purge\.run\(""") to (setOf("core/main/Removals.kt") to "the purge is run by the writer, after its guards"),
        Regex("""(?<!class )BucketPurge\(""") to (setOf("core/main/Removals.kt") to "the bucket the purge erases in is made by the writer"),
        Regex("""\.bury\(""") to (setOf("core/main/Removals.kt") to "only the writer puts a tombstone in the journal"),
        Regex("""\.flushRemoval\(""") to (setOf("core/main/Removals.kt") to "only the writer stores a tombstone"),
        Regex("""\.copyBack\(""") to (setOf("core/main/Removals.kt") to "only a put back copies a version back"),
        Regex("""(?<![A-Za-z])(?<!class )Removals\(""") to (setOf("core/main/Repository.kt") to "the writer is made in one place, with stamped files"),
        Regex("""(?<![A-Za-z])(?<!class )RemovalQueue\(""") to (setOf("core/main/Repository.kt") to "the queue is made in one place, stamped"),
        // LedgerPortOf is the Rust engine's ledger port: it passes on that engine's run, which reads the list as the Kotlin run does, and decides nothing itself.
        Regex("""\.markRemoved\(""") to
            (setOf("core/main/Removals.kt", "core/main/BackupEngine.kt", "core/main/LedgerPortOf.kt") to "a ledger row is called deleted by the writer, or by a run that read it in the list"),
    )

    @Test
    fun everyDeletionGoesThroughTheOneWriter() {
        val all = sources()
        assertTrue("the scan reads the sources", all.keys.containsAll(listOf("core/main/Removals.kt", "core/main/Purge.kt", "core/main/S3Client.kt", "transport-jdk/testFixtures/CloudRig.kt")))
        for ((call, rule) in rules) {
            val (allowed, why) = rule
            val used = all.filterValues { call.containsMatchIn(it) }.keys
            assertEquals("$why (${call.pattern})", emptySet<String>(), used - allowed)
            assertEquals("a rule that matches nothing any more: ${call.pattern}", allowed, used)
        }
    }

    @Test
    fun theOnlyDeleteRequestsOfABucketAreTheEraseAndAnUnfinishedUploadsEnd() {
        val all = sources()
        // What sends: the fixtures hold the fake servers, which answer such a request and send none.
        val sending = all.filterKeys { "/main/" in it }.filterValues { "\"DELETE\"" in it }.mapValues { (_, text) -> text.lines().filter { "\"DELETE\"" in it }.map { it.trim() } }
        // The share service is another server with its own gateway: it deletes a link there, never an object here.
        val bucket = sending - setOf("core/main/ServiceRegistrar.kt", "transport-jdk/main/ShareGateway.kt")
        assertEquals(setOf("core/main/S3Client.kt"), bucket.keys)
        val lines = bucket.getValue("core/main/S3Client.kt")
        assertEquals(lines.toString(), 2, lines.size)
        assertTrue("the erase can name nothing but o/<id> and t/<id>", lines.any { "key(Purge.name(kind, id))" in it })
        assertTrue("the other ends an upload that was never completed", lines.any { "\"uploadId\" to uploadId" in it })
    }

    @Test
    fun noHostCanReachTheWriter() {
        val all = sources()
        // Nothing that ships calls the entry point: it is declared, held back, and waits for the screens.
        assertEquals(emptySet<String>(), all.filterValues { Regex("""\.removals\(""").containsMatchIn(it) }.keys)
        val repository = all.getValue("core/main/Repository.kt")
        assertTrue(Regex("""@SealedBucketInternal\s+fun removals\(""").containsMatchIn(repository))
        for (name in listOf("Removals.kt", "RemovalFiles.kt", "Purge.kt", "RemovalRules.kt")) {
            val text = all.getValue("core/main/$name")
            val open = Regex("""(?m)^(?:(?:data|sealed|enum|fun) )*(?:class|interface|object) (\w+)""").findAll(text).map { it.groupValues[1] }.toList()
            val held = Regex("""@SealedBucketInternal\s+(?:(?:data|sealed|enum|fun) )*(?:class|interface|object) (\w+)""").findAll(text).map { it.groupValues[1] }.toList()
            assertTrue("$name declares types", open.isNotEmpty())
            assertEquals("every type of $name is held back from a host", open, held)
        }
        // The fixtures ship in a host's debug build: none of them names the writer.
        val fixtures = all.filterKeys { "/testFixtures/" in it }.filterValues { Regex("""\b(Removals|RemovalQueue|RemovalMode|BucketPurge)\b""").containsMatchIn(it) }.keys
        assertEquals(emptySet<String>(), fixtures)
    }
}

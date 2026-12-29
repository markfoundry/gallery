package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.net.SourceScan as CodeScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The core's test fixtures are on the debug build's classpath for the debug harnesses, so in a debug build every main source could
 * reach them too, and only a release compile would notice. So no main source names a fixture, and the debug sources name only
 * [HarnessKit]. The names come from the fixtures' own top-level declarations, so a new fixture is covered without a change here.
 */
class CoreFixturesGuardTest {
    private val fixtures = File(SourceScan.packageModules.single { it.name == "cloudcore" }, "src/testFixtures/kotlin")
    private val debugMayUse = setOf("HarnessKit")

    private fun kotlin(root: File): List<File> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun names(): Set<String> = kotlin(fixtures).flatMap { f ->
        Regex("""^(?:(?:data|sealed|abstract|open)\s+)*(?:object|class|interface|fun|val)\s+(\w+)""", RegexOption.MULTILINE).findAll(CodeScan.withoutComments(f.readText())).map { it.groupValues[1] }.toList()
    }.toSet()

    private fun naming(root: File, names: Set<String>): List<String> = kotlin(root).flatMap { f ->
        CodeScan.codeLines(f.readText()).flatMap { (n, line) -> names.filter { Regex("""\b$it\b""").containsMatchIn(line) }.map { "${f.path}:$n: $it" } }
    }

    @Test
    fun noMainSourceNamesAFixture() {
        assertEquals("main code must not use the core's test fixtures (a release build does not have them)", emptyList<String>(), naming(File("src/main"), names()))
    }

    @Test
    fun theDebugSourcesUseOnlyTheHarnessKit() {
        assertEquals("debug code reaches the core only through HarnessKit", emptyList<String>(), naming(File("src/debug"), names() - debugMayUse))
    }

    @Test
    fun theGuardSeesWhatItShould() {
        // An empty list of names, or a debug tree it cannot read, would pass for the wrong reason.
        assertTrue(names().toString(), names().containsAll(setOf("CoreKit", "HarnessKit", "RecordingLog")))
        assertTrue("the restore harness uses HarnessKit", naming(File("src/debug"), debugMayUse).isNotEmpty())
        assertTrue(kotlin(File("src/main")).size > 500)
    }
}

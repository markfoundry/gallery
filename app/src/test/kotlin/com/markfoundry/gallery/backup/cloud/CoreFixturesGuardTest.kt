package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The package's test fixtures (the Kotlin engine the Rust one is held against, the fakes, the harness kit) are on the debug build's classpath, so in a
 * debug build every main source of the app could reach them too, and only a release compile would notice. So no main source names a fixture, and the
 * debug sources name only those listed. The names are the fixtures' own top-level declarations, by their full name (the app has a `LibraryIndex` of its
 * own), so a new fixture is covered without a change here.
 */
class CoreFixturesGuardTest {
    private val debugMayUse = setOf(
        // What a harness reads of the format and of the network that is not the package's API.
        "backup.cloud.HarnessKit", "net.LoopbackNet", "backup.cloud.parseHeader", "backup.cloud.library.CloudChunks",
        // RestoreHarnessActivity runs a backup and a restore of the Kotlin engine over a bucket in memory; the others read or write its files for it.
        "backup.BackupEngine", "backup.KeyedTarget", "backup.cloud.library.ChunkedObject", "backup.cloud.library.CloudReader", "backup.cloud.restore.BucketReader",
        "backup.cloud.restore.LedgerOf", "backup.cloud.restore.RestoreEngine", "backup.cloud.restore.RestoreQueueFile", "backup.cloud.CloudSecrets",
    )

    private fun kotlin(root: File): List<File> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private val declaration = Regex("""^(?:(?:data|sealed|abstract|open|inline|suspend|fun|const|annotation|enum)\s+)*(?:object|class|interface|fun|val)\s+(?:<[^>]*>\s+)?(?:[\w.<>?]+\.)?(\w+)""", RegexOption.MULTILINE)

    /** The top-level names of [set] in the package's modules, under the package's namespace (`backup.cloud.Host`). */
    private fun declared(set: String): Set<String> = SourceScan.packageModules.flatMap { kotlin(File(it, "src/$set/kotlin")) }.flatMap { f ->
        val code = SourceScan.code(f)
        val pkg = Regex("""(?m)^package com\.markfoundry\.sealedbucket\.?(\S*)""").find(code)?.groupValues?.get(1) ?: error("no package: $f")
        declaration.findAll(code).map { "$pkg.${it.groupValues[1]}" }
    }.toSet()

    /** A name main declares too (a class with a fixture function beside it) is main's. */
    private val fixtures by lazy { declared("testFixtures") - declared("main") }

    private val full = Regex("""\bcom\.markfoundry\.sealedbucket\.([\w.]+\*?)""")

    /** The fixtures [code] names, by an import or in full; an import of a whole package is refused as it is, for it says nothing of what it takes. */
    private fun naming(code: String): Set<String> = full.findAll(code).map { it.groupValues[1] }.mapNotNull { said -> if (said.endsWith("*")) said else fixtures.firstOrNull { said == it || said.startsWith("$it.") } }.toSet()

    private fun naming(root: File): Map<String, Set<String>> = kotlin(root).associate { it.path to naming(SourceScan.code(it)) }.filterValues { it.isNotEmpty() }

    @Test
    fun noMainSourceNamesAFixture() {
        assertEquals("main code must not use the package's test fixtures (a release build does not have them)", emptyMap<String, Set<String>>(), naming(File("src/main")))
    }

    @Test
    fun theDebugSourcesUseOnlyTheFixturesListed() {
        assertEquals("a fixture the debug code starts or stops using is a change to review here", debugMayUse, naming(File("src/debug")).values.flatten().toSet())
    }

    @Test
    fun theGuardSeesWhatItShould() {
        // An empty list of names would pass for the wrong reason.
        for (name in listOf("backup.cloud.CoreKit", "backup.cloud.HarnessKit", "backup.cloud.KotlinRepository", "backup.cloud.share.ShareManifest", "net.BucketGateway")) assertTrue(name, name in fixtures)
        assertTrue("main's own", "backup.cloud.Host" !in fixtures && "backup.cloud.Repository" !in fixtures)
        assertEquals(setOf("backup.cloud.share.ShareManifest"), naming("import com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest"))
        assertEquals(setOf("backup.cloud.share.ShareManifest"), naming("val n = com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest.MAX_ITEMS"))
        assertEquals(setOf("net.*"), naming("import com.markfoundry.sealedbucket.net.*"))
        assertEquals(emptySet<String>(), naming("import com.markfoundry.gallery.data.LibraryIndex\nimport com.markfoundry.sealedbucket.backup.cloud.Host"))
        assertTrue(kotlin(File("src/main")).size > 500)
    }
}

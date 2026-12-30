package com.markfoundry.sealedbucket

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The package's API cannot grow unseen (split step 8, F3). Every declaration a host may call (public all the way out and not marked
 * `@SealedBucketInternal`, in both modules: each top-level type, each member, each facade's methods) is a row of the committed page
 * `PACKAGE_API.md`, and the page has no row the sources lost. The one reader of the sources is `tools/package-api/package_api.py`,
 * run here with `--check`, so the normal suite fails the moment a public declaration appears, goes or changes its signature without the
 * page changing with it. After a change meant to be made, run `python3 -I -B tools/package-api/package_api.py --write` from the
 * repository root and commit the page with it. No python3 is a failure here, not a skip: a guard that is skipped guards nothing.
 */
class PackageApiListTest {
    @get:Rule val tmp = TemporaryFolder()

    // Run from kotlin/core: the package root is two folders up.
    private val repo = File("../..").canonicalFile
    private val tool = File(repo, "tools/package-api/package_api.py")

    @Test
    fun thePageListsExactlyWhatTheSourcesLetAHostCall() {
        assertTrue("the API tool is missing: ${tool.path}", tool.isFile)
        // Its output goes to a file, so a tool that hangs is ended by the wait below instead of holding a read of its output for ever.
        val said = tmp.newFile("check.txt")
        val run = ProcessBuilder("python3", "-I", "-B", tool.path, "--check").directory(repo).redirectErrorStream(true).redirectOutput(said).start()
        if (!run.waitFor(2, TimeUnit.MINUTES)) {
            run.destroyForcibly()
            fail("the API tool did not finish in 2 minutes")
        }
        val fix = "run python3 -I -B tools/package-api/package_api.py --write and commit PACKAGE_API.md with the change"
        assertEquals("${said.readText()}\nWhat a host may call is not what the page says: $fix", 0, run.exitValue())
    }

    @Test
    fun thePageCountsItsRowsAndNamesTheFacades() {
        // So that a tool that reads nothing and a page with no rows cannot pass the check above together.
        val page = PackageSource.pages.single().readLines()
        val rows = page.dropWhile { it != "## What a host may call" }.drop(1).takeWhile { !it.startsWith("## ") }.filter { it.startsWith("| `") }
        val count = page.firstNotNullOf { Regex("""^(\d+) declarations a host may call""").find(it) }.groupValues[1].toInt()
        assertEquals("the page's count is its rows", count, rows.size)
        assertTrue("it sees the package's declarations: $count", count > 1000)
        val names = rows.map { it.split("|")[2].trim().trim('`') }.toSet()
        val facades = listOf("Host", "Repository", "BucketSetup", "LibraryVisit", "RestoreJob", "ShareLinks")
        assertEquals("the facades are top-level rows", emptyList<String>(), facades.filterNot { it in names })
    }
}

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
        // One engine opens a place's two files, and it is not the Kotlin one: not even the entry points name that (docs/RUST_WIRING.md, row 9).
        assertEquals("the package's Kotlin writer is a test oracle", emptyList<String>(), files.filter { "KotlinRemovals" in it.readText() }.map { it.path })
        // Each entry point is one file, under the app's own delete package: a second file of the same name elsewhere would pass the name check.
        for (name in entryPoints) assertEquals(name, listOf("src/main/kotlin/com/markfoundry/gallery/backup/cloud/removal/$name"), files.filter { it.name == name }.map { it.path })
    }

    /** What may be called, and the only files that may call it. */
    private val rules: Map<Regex, Pair<Set<String>, String>> = mapOf(
        Regex("""\.request\(.*RemovalMode""") to (setOf("PhoneCloudDeletes.kt") to "a request is saved only by the screens' entry point"),
        Regex("""\.removals\.run\(""") to (setOf("CloudDeleteWorker.kt") to "the writer runs only as the worker's work, never from a tap"),
        Regex("""(?<![A-Za-z])(?<!class )PhoneCloudDeletes\(""") to (setOf("CloudRoutes.kt") to "the entry point is made for the Cloud library's visit only"),
        Regex("""\bdeletes\.delete\(|\.eraseNow\(""") to (setOf("DeleteSheets.kt") to "a delete and an erase are asked only by a confirm sheet"),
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

    private val sheetsFile = File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/DeleteSheets.kt")

    /** A call that deletes or erases, as a screen makes it. */
    private val deleting = Regex("""\bdeletes\.delete\(|\.eraseNow\(""")

    /** What runs by itself when a screen is drawn or changes, with no tap: nothing that deletes may sit in one. */
    private val effects = listOf("LaunchedEffect", "SideEffect", "DisposableEffect", "produceState", "snapshotFlow", "derivedStateOf", "remember", "rememberSaveable", "rememberUpdatedState")

    /** Every call of [name] in [text]: its arguments (empty without a list) and the span of its trailing block (null without one). */
    private fun callsWithBlock(text: String, name: String): List<Pair<String, IntRange?>> = Regex("""(?<![\w.])${Regex.escape(name)}\s*(?=[({])""").findAll(text).map { m ->
        var i = m.range.last + 1
        var args = ""
        if (text[i] == '(') {
            val end = SourceScan.close(text, i)
            args = text.substring(i + 1, end)
            i = end + 1
            while (i < text.length && text[i].isWhitespace()) i++
        }
        val block = if (i < text.length && text[i] == '{') i..SourceScan.close(text, i) else null
        args to block
    }.toList()

    /** Why [text] may not ship: a deleting call outside the click of a red button that waits for the typed count, or inside something that runs with no tap. */
    private fun unguarded(text: String): List<String> {
        val clicks = callsWithBlock(text, "RedButton").filter { (args, block) -> block != null && "enabled = page.mayConfirm(typed)" in args }.map { it.second!! }
        val alone = effects.flatMap { name -> callsWithBlock(text, name).mapNotNull { (_, block) -> block?.let { name to it } } }
        return deleting.findAll(text).flatMap { call ->
            val at = call.range.first
            val line = text.substring(0, at).count { it == '\n' } + 1
            buildList {
                if (clicks.none { at in it }) add("line $line: ${call.value} is not in the click of a red button that waits for the typed count")
                alone.filter { at in it.second }.forEach { add("line $line: ${call.value} runs inside ${it.first}, with no tap") }
            }
        }.toList()
    }

    @Test
    fun theRedButtonOfEachConfirmStepIsOffUntilTheCountIsTyped() {
        val sheets = SourceScan.code(sheetsFile)
        // Every RedButton that is drawn is enabled by its page's own rule, and each has a click.
        val buttons = callsWithBlock(sheets, "RedButton").filter { "label: String" !in it.first }
        assertEquals("the delete sheet and the erase step", 2, buttons.size)
        for ((args, block) in buttons) assertTrue(args, "enabled = page.mayConfirm(typed)" in args && block != null)
        assertEquals("no other button deletes or erases", 2, deleting.findAll(sheets).count())
    }

    @Test
    fun aDeleteOrAnEraseIsCalledOnlyInsideTheClickOfItsRedButtonNeverByItself() {
        // In every source that ships: the call sits in the block that runs on the tap, and in nothing that runs when a screen is drawn.
        val sources = shipped().filter { it.extension == "kt" }
        val found = sources.flatMap { f -> unguarded(SourceScan.code(f)).map { "${f.path}: $it" } }
        assertEquals(emptyList<String>(), found)
        assertEquals("both calls were looked at", 2, deleting.findAll(SourceScan.code(sheetsFile)).count())

        // The check itself: the same call moved out of the click, or into an effect, is found.
        val good = """RedButton(page.button, enabled = page.mayConfirm(typed) && !asking.value) { scope.launch { deletes.delete(items) } }"""
        assertEquals(emptyList<String>(), unguarded(good))
        val inEffect = """LaunchedEffect(asking) { if (asking) deletes.delete(items) }
            RedButton(page.button, enabled = page.mayConfirm(typed)) { asking = true }"""
        assertEquals(2, unguarded(inEffect).size)
        assertTrue(unguarded(inEffect).any { "LaunchedEffect" in it })
        val effectInClick = """RedButton(page.button, enabled = page.mayConfirm(typed)) { val x = remember { deletes.eraseNow(chosen) } }"""
        assertTrue(unguarded(effectInClick).single().contains("remember"))
        val otherButton = """RedButton(page.button, enabled = page.mayConfirm(typed)) { }
            TextButton(onClick = { scope.launch { deletes.delete(items) } }) { }"""
        assertTrue(unguarded(otherButton).single().contains("not in the click"))
        val noCount = """RedButton(page.button, enabled = true) { scope.launch { deletes.eraseNow(chosen) } }"""
        assertTrue(unguarded(noCount).single().contains("not in the click"))
        val asArgument = """RedButton(page.button, enabled = page.mayConfirm(typed), onClick = deletes.delete(items)) { }"""
        assertTrue("a call made while the button is drawn is not its click", unguarded(asArgument).single().contains("not in the click"))
    }

    @Test
    fun theDeleteSheetCannotBeLeftBetweenTheTapAndItsAnswer() {
        val sheets = SourceScan.code(sheetsFile)
        val sheet = sheets.substring(sheets.indexOf("fun DeleteSheet(")).let { it.substring(0, SourceScan.close(it, it.indexOf('{', it.indexOf(')'))) + 1) }
        // The save and its answer are one piece that a closed sheet does not cut, and the sheet stays until it is answered.
        assertTrue(sheet.contains("askedInOnePiece({ deletes.delete(items) })"))
        assertTrue(sheets.contains("internal suspend fun <T> askedInOnePiece(ask: suspend () -> T, then: (T) -> Unit) = withContext(NonCancellable) { then(ask()) }"))
        assertTrue(sheet.contains("val leave = { if (!asking.value) onDismiss() }"))
        assertTrue(sheet.contains("val mayLeave = remember(asking) { { _: SheetValue -> !asking.value } }"))
        assertTrue(sheet.contains("val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = mayLeave)"))
        assertTrue(sheet.contains("ModalBottomSheet(onDismissRequest = leave, sheetState = sheet)"))
        assertEquals("no way out of the sheet goes round it", 0, Regex("""onDismiss\b(?!\()""").findAll(sheet.substringAfter("val leave")).count())
        assertTrue(sheet.contains("TextButton(onClick = leave, enabled = !asking.value"))
    }
}

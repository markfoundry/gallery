package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What no type can hold about the screens of Free up space (they delete the owner's photos, to Trash first): the only way a photo
 * leaves is the engine's move after the confirm, nothing else here can delete or write, and the debug harness is not in the release.
 */
class FreeUpUiGuardTest {
    private fun ui(): List<Pair<String, String>> = SourceScan.files().filter { (rel, _) -> rel.startsWith("ui/freeup/") }.map { (rel, f) -> rel to SourceScan.code(f) }

    private val FORWARDER = "ui/freeup/ForwardingRequests.kt"

    private fun controller(): String = ui().single { it.first == "ui/freeup/FreeUpController.kt" }.second

    @Test
    fun theScanSeesTheScreens() {
        val names = ui().map { it.first.substringAfterLast('/') }
        assertTrue(names.containsAll(listOf("FreeUpController.kt", "FreeUpScreen.kt", "FreeUpChoices.kt", "FreedScreen.kt", "FreeUpCard.kt", "FreeUpHost.kt", "FreeUpText.kt", "FreeUpPage.kt")))
    }

    @Test
    fun theOnlyCallThatMovesPhotosIsInTheConfirmAndSitsBehindIt() {
        val calls = ui().flatMap { (rel, text) -> Regex("""\bengine\.move\(""").findAll(text).map { rel to it.range.first }.toList() }
        assertEquals(1, calls.size)
        val (rel, at) = calls.single()
        assertEquals("ui/freeup/FreeUpController.kt", rel)
        val text = controller()
        val fn = text.indexOf("fun confirmMove()")
        assertTrue("confirmMove exists", fn > 0)
        val end = SourceScan.close(text, text.indexOf('{', fn))
        assertTrue("the move is inside confirmMove", at in fn..end)
        // The confirm must be up, no move may run, nothing may be busy: all three before anything else happens.
        val guard = text.substring(text.indexOf('{', fn) + 1).trimStart().lines().first().trim()
        assertTrue(guard, guard.contains("val s = state.value"))
        assertTrue(text.substring(fn, at).contains("if (!s.confirming || s.move != null || s.busy) return"))
        // And the confirm is the only thing that sets `move`.
        assertEquals(1, Regex("""move = MoveRun\(""").findAll(text).count())
    }

    @Test
    fun theConfirmIsOnlyReachedFromTheConfirmButtonAndOnlyShownByTheAsk() {
        val text = controller()
        val performs = Regex("""FreeUpAction\.(\w+)\s*->\s*confirmMove\(\)""").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(listOf("CONFIRM_MOVE"), performs)
        assertEquals(1, Regex("""\bconfirmMove\(\)""").findAll(text).count { text.substring(maxOf(0, it.range.first - 4), it.range.first) != "fun " })
        // confirming is set true in one place: the ask.
        assertEquals(1, Regex("""confirming = true""").findAll(text).count())
        val other = ui().filter { it.first != "ui/freeup/FreeUpController.kt" }.filter { Regex("""confirmMove\(|confirming\s*=\s*true""").containsMatchIn(it.second) }.map { it.first }
        assertEquals("no screen confirms for the user:", emptyList<String>(), other)
    }

    @Test
    fun theConfirmIsTheDotKitsDialogWithTwoWaysOutAndNoTickBox() {
        val screen = ui().single { it.first == "ui/freeup/FreeUpScreen.kt" }.second
        assertTrue(screen.contains("AlertDialog("))
        assertFalse("nothing to tick to agree", screen.contains("Checkbox(") || screen.contains("Switch("))
        // Back and a tap outside are the cancel button, never the confirm.
        assertTrue(screen.contains("onDismissRequest = { act(c.cancel.action) }"))
        assertTrue(screen.contains("act(c.confirm.action)"))
        // The page shows the confirm only while the controller says it was asked for, and only with something to move.
        val page = ui().single { it.first == "ui/freeup/FreeUpPage.kt" }.second
        assertTrue(page.contains("val confirm = if (ui.confirming && s.verified > 0) {"))
        assertTrue(page.contains("act(FreeUpAction.CONFIRM_MOVE, locale = locale),\n"))
    }

    @Test
    fun noScreenHasAnotherWayToDeleteOrWrite() {
        val forbidden = listOf(
            ".trash(", ".restore(", "deletePermanently", "createDeleteRequest", "createTrashRequest", "createWriteRequest", "IS_TRASHED",
            "ContentValues", "ContentResolver", "contentResolver", "resolver.", "openOutputStream", "deleteDocument", "renameDocument",
            "MediaStore.", "FileOutputStream", "Files.delete", "deleteRecursively", "\"w\"", "\"rw\"",
        )
        val bad = ui().flatMap { (rel, text) -> forbidden.filter { it in text && !(rel == FORWARDER && it in listOf(".trash(", ".restore(")) }.map { "$rel: $it" } }
        assertEquals("a screen of Free up space only asks the engine:", emptyList<String>(), bad)
        // The one exception passes the shell's requests on, call for call, and is the only place that names them.
        val forwarder = ui().single { it.first == FORWARDER }.second
        assertEquals(listOf("current().trash(items)", "current().restore(items)"), Regex("""\bcurrent\(\)\.(?:trash|restore)\(\w+\)""").findAll(forwarder).map { it.value }.toList())
        assertEquals(2, Regex("""\.(?:trash|restore)\(""").findAll(forwarder).count())
        val deletes = ui().flatMap { (rel, text) -> Regex("""\b(\w+)\.delete\(""").findAll(text).map { "$rel: ${it.groupValues[1]}" }.toList() }
        assertEquals(emptyList<String>(), deletes)
    }

    @Test
    fun theShellsMediaActionsAreUsedOnlyAsTheRequestsOfTheEngine() {
        val uses = ui().flatMap { (rel, text) ->
            Regex("""(?<![\w.])actions\.(\w+)""").findAll(text).map { "$rel: ${it.groupValues[1]}" }.toList()
        }
        assertEquals(listOf("ui/freeup/FreeUpHost.kt: freeUpRequests"), uses)
    }

    @Test
    fun theHarnessIsDebugOnly() {
        val main = File("src/main")
        val inMain = main.walkTopDown().filter { it.isFile && "FreeUpHarness" in it.readText() || it.isFile && "FreeUpScenarios" in it.name }.map { it.name }.toList()
        assertEquals("the harness and its fakes are not in the release:", emptyList<String>(), inMain)
        assertTrue(File("src/debug/kotlin/com/markfoundry/gallery/FreeUpHarnessActivity.kt").isFile)
        assertTrue(File("src/debug/AndroidManifest.xml").readText().contains("FreeUpHarnessActivity"))
    }

    @Test
    fun theEngineIsReachedThroughTheHostAndTheCardOnly() {
        val users = ui().filter { Regex("""\bFreeUp\.engine\(""").containsMatchIn(it.second) }.map { it.first.substringAfterLast('/') }.sorted()
        assertEquals(listOf("FreeUpCard.kt", "FreeUpHost.kt"), users)
    }
}

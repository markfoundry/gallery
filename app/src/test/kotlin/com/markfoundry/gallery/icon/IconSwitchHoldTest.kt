package com.markfoundry.gallery.icon

import java.io.File
import com.markfoundry.gallery.SourceScan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hold work takes so the launcher icon waits (docs/ICON.md), and the places that take it. */
class IconSwitchHoldTest {
    @Test
    fun aHoldIsHeldUntilReleasedAndNothingIsHeldBefore() {
        val holds = IconSwitchHold()
        assertFalse(holds.isHeld)
        val hold = holds.take("editor")
        assertTrue(holds.isHeld)
        assertEquals(listOf("editor"), holds.reasons)
        hold.release()
        assertFalse(holds.isHeld)
    }

    @Test
    fun twoHoldsAreCountedAndEachReleaseFreesOnlyItsOwn() {
        val holds = IconSwitchHold()
        val a = holds.take("save")
        val b = holds.take("cutout")
        a.release()
        assertTrue("b is still held", holds.isHeld)
        assertEquals(listOf("cutout"), holds.reasons)
        b.release()
        assertFalse(holds.isHeld)
    }

    @Test
    fun releasingTwiceNeverFreesSomeoneElsesHold() {
        val holds = IconSwitchHold()
        val a = holds.take("a")
        val b = holds.take("b")
        a.release()
        a.release()
        a.release()
        assertTrue(holds.isHeld)
        assertEquals(listOf("b"), holds.reasons)
        b.release()
        assertFalse(holds.isHeld)
    }

    @Test
    fun theSameReasonTwiceIsTwoHolds() {
        val holds = IconSwitchHold()
        val a = holds.take("editor")
        val b = holds.take("editor")
        a.release()
        assertTrue(holds.isHeld)
        b.release()
        assertFalse(holds.isHeld)
    }

    @Test
    fun duringHoldsWhileTheBlockRunsAndReleasesWhenItEnds() = runBlocking {
        val holds = IconSwitchHold()
        var seen = false
        val out = holds.during("copy") { seen = holds.isHeld; 42 }
        assertTrue(seen)
        assertEquals(42, out)
        assertFalse(holds.isHeld)
    }

    @Test
    fun duringReleasesWhenTheBlockFails() = runBlocking {
        val holds = IconSwitchHold()
        try {
            holds.during("copy") { throw IllegalStateException("no") }
        } catch (_: IllegalStateException) {
        }
        assertFalse(holds.isHeld)
    }

    @Test
    fun duringReleasesWhenTheScreenGoesAwayAndCancelsTheWork() = runBlocking {
        val holds = IconSwitchHold()
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            holds.during("save") {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        started.await()
        assertTrue(holds.isHeld)
        job.cancelAndJoin()
        assertFalse(holds.isHeld)
    }

    @Test
    fun theAppHasOneGlobalSetAndTheCompanionHelpersUseIt() {
        assertFalse(IconSwitchHold.held)
        val hold = IconSwitchHold.take("test")
        try {
            assertTrue(IconSwitchHold.held)
            assertTrue(IconSwitchHold.global.isHeld)
        } finally {
            hold.release()
        }
        assertFalse(IconSwitchHold.held)
    }

    // --- where the app takes it -------------------------------------------------------------------------------------------------

    private fun source(path: String) = SourceScan.code(File(SourceScan.main, path))

    @Test
    fun theEditorAndTheCutoutScreenHoldTheSwitchForTheWholeScreen() {
        // The edit history, a slider or markup stroke in progress, a save, a replace and a restore all live in the editor's route;
        // the model run, the write and the share live in the cut-out screen. A hold keyed to the composition covers all of them.
        for ((path, why) in listOf("ui/editor/EditorScreen.kt" to "editor", "ui/viewer/cutout/CutoutScreen.kt" to "cutout")) {
            val text = source(path)
            assertEquals(path, 1, Regex("""HoldIconSwitch\("$why"\)""").findAll(text).count())
            // At the top of the composable, before the theme wrapper that holds the content (no condition that could miss a case).
            val call = text.indexOf("HoldIconSwitch(\"$why\")")
            assertTrue(path, call < text.indexOf("EditorTheme(settings)"))
            assertFalse(path, Regex("""HoldIconSwitch\("$why",""").containsMatchIn(text))
        }
    }

    @Test
    fun theWorkThatLivesInAScreensScopeTakesTheHold() {
        val media = source("actions/MediaActions.kt")
        for (fn in listOf("suspend fun copyTo(", "suspend fun moveTo(", "suspend fun transferAll(")) {
            val at = media.indexOf(fn)
            assertTrue(fn, at >= 0)
            val body = media.substring(at, minOf(media.length, at + 900))
            assertTrue("$fn holds the switch", body.contains("IconSwitchHold.during("))
        }
        // The share: held until the preparing job is over (the sheet opens from this activity when it is done).
        val share = media.substring(media.indexOf("fun share(items: List<MediaItem>, stripLocation: Boolean)"))
        val shareBody = share.substring(0, share.indexOf("\n    }\n"))
        assertTrue(shareBody.contains("IconSwitchHold.take(\"share\")"))
        assertTrue(shareBody.contains("hold.release()"))
        assertTrue(shareBody.contains("invokeOnCompletion"))
        // The date write (in the dialog's scope: several photos, with progress and Cancel).
        val dates = source("ui/dates/DateEditDialog.kt")
        assertTrue(Regex("""IconSwitchHold\.during\("date write"\) \{ files\.writeDates\(""").containsMatchIn(dates))
        // The removal of the location in the viewer's scope: the write, and each of the two undo writes (not the snackbar between them).
        val removal = source("ui/viewer/RemoveLocationDialog.kt")
        val say = removal.substring(removal.indexOf("suspend fun removeLocationAndSay("))
        assertTrue(Regex("""val r = IconSwitchHold\.during\("remove location"\) \{ writes\.removeLocation\(item, mode\) \}""").containsMatchIn(say))
        assertTrue(Regex("""IconSwitchHold\.during\("undo remove location"\) \{ writes\.undoReplace\(item\) \}""").containsMatchIn(say))
        assertTrue(Regex("""IconSwitchHold\.during\("undo remove location"\) \{ writes\.trashCopies\(listOf\(r\.copy\)\) \}""").containsMatchIn(say))
        assertEquals("no write outside a hold", 3, Regex("""IconSwitchHold\.during\(""").findAll(say).count())
        assertEquals(1, Regex("""writes\.removeLocation\(""").findAll(say).count())
        assertEquals(1, Regex("""writes\.undoReplace\(""").findAll(say).count())
        assertEquals(1, Regex("""writes\.trashCopies\(""").findAll(say).count())
        // The Undo of a replace that outlives the editor (the snackbar's): its undoReplace is inside a hold.
        val sheet = source("ui/editor/SaveChoiceSheet.kt")
        assertEquals(1, Regex("""writes\.undoReplace\(""").findAll(sheet).count())
        assertTrue(Regex("""IconSwitchHold\.during\("undo replace"\) \{ writes\.undoReplace\(item\) \}""").containsMatchIn(sheet))
        // The Undo of a conversion or a compress: the whole of it is held, the Restore dialog of the JPGs (restoreAll) and the write dialog of an
        // original put back (putOriginalBack) alike, since both show from the activity.
        val single = source("convert/SingleEngine.kt")
        val undo = Regex(Regex.escape("""suspend fun undo(dones: List<SingleDone>, replaced: Map<Long, MediaItem> = emptyMap()): Unit = IconSwitchHold.during("undo convert or compress") {""")).find(single)
        assertTrue("SingleEngine.undo holds the switch for all of it", undo != null)
        val held = single.substring(undo!!.range.last, SourceScan.close(single, undo.range.last))
        assertTrue("the plan runs inside the hold", held.contains("SingleUndo.run(SingleUndo.plan(dones), UndoPort(replaced))"))
        assertEquals("one Undo runs the port", 1, Regex("""UndoPort\(""").findAll(single.substringBefore("private inner class UndoPort")).count())
        assertEquals(1, Regex("""writes\.undoReplace\(""").findAll(single).count())
        assertEquals("no hold of its own inside, nested in the whole one", 1, Regex("""IconSwitchHold\.during\(""").findAll(single).count())
        // A Vault task.
        val vault = source("vault/VaultController.kt")
        val launch = vault.substring(vault.indexOf("private fun launchTask("))
        assertTrue(launch.contains("IconSwitchHold.take(\"vault task\")") && launch.contains("invokeOnCompletion { hold.release() }"))
    }
}

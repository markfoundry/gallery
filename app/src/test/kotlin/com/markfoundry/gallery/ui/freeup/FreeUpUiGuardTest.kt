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
    fun freedUpAndTheCardAreGivenTheBucketThatCannotBeUsedNowAndEveryCountOfAnotherOne() {
        val freed = ui().single { it.first == "ui/freeup/FreedScreen.kt" }.second
        assertTrue(freed.contains("remember(freed, ui.summary.destination, ui.summary.refusedBucket, ui.driveName)"))
        assertTrue(freed.contains("FreedList.page(freed.orEmpty(), ui.summary.destination, ui.driveName, refused = ui.summary.refusedBucket)"))
        val card = ui().single { it.first == "ui/freeup/FreeUpCard.kt" }.second
        // A bucket's backup and a drive's: the card's Trash line has every count, the photos of another bucket among them.
        assertTrue(card.contains("goneElsewhere = f.summary.goneElsewhere, notLookedElsewhere = f.summary.notLookedElsewhere,"))
        assertTrue(card.contains("BucketText.trashCardLine(f.summary)"))
        assertEquals(1, Regex("""trashCardLine\(""").findAll(card).count())
    }

    @Test
    fun theScanSeesTheScreens() {
        val names = ui().map { it.first.substringAfterLast('/') }
        assertTrue(names.containsAll(listOf("FreeUpController.kt", "FreeUpScreen.kt", "FreeUpChoices.kt", "FreedScreen.kt", "FreeUpCard.kt", "FreeUpHost.kt", "FreeUpText.kt", "FreeUpPage.kt")))
    }

    @Test
    fun theOnlyCallThatMovesPhotosIsInTheConfirmAndSitsBehindIt() {
        // Any receiver ("engine", "e", a chain split over lines), and a call with no receiver: nothing else here may move a photo.
        val calls = ui().flatMap { (rel, text) -> Regex("""(?:\.\s*|(?<![\w.])(?<!fun ))move\s*\(""").findAll(text).map { rel to it.range.first }.toList() }
        assertEquals(1, calls.size)
        val (rel, at) = calls.single()
        assertEquals("ui/freeup/FreeUpController.kt", rel)
        val text = controller()
        val fn = text.indexOf("fun confirmMove()")
        assertTrue("confirmMove exists", fn > 0)
        val end = SourceScan.close(text, text.indexOf('{', fn))
        assertTrue("the move is inside confirmMove", at in fn..end)
        assertTrue("and it is the engine's", Regex("""engine\s*\.\s*move\s*\(""").containsMatchIn(text.substring(at - 20, at + 10)))
        // The confirm must be up, no move may run, nothing may be busy: all three before anything else happens.
        val guard = text.substring(text.indexOf('{', fn) + 1).trimStart().lines().first().trim()
        assertTrue(guard, guard.contains("val s = state.value"))
        assertTrue(text.substring(fn, at).contains("if (!s.confirming || s.move != null || s.busy) return"))
        // And the confirm is the only thing that sets `move`.
        assertEquals(1, Regex("""move = MoveRun\(""").findAll(text).count())
    }

    @Test
    fun theScreenIsKeptOnWhileMovingAndLetGoOtherwise() {
        // The screen's own timeout is ON_STOP, which stops the move (the Moving note says so): it is kept on while photos move, and only then.
        val screen = ui().single { it.first == "ui/freeup/FreeUpScreen.kt" }.second
        assertTrue(screen.contains("val moving = page.step == FreeUpStep.MOVING"))
        assertTrue(screen.contains("DisposableEffect(view, moving)"))
        // Written only while moving, and let go only by the effect that set it: the view is the activity's, shared with the viewer's keep-on.
        assertTrue(screen.contains("if (moving) view.keepScreenOn = true"))
        assertTrue(screen.contains("onDispose { if (moving) view.keepScreenOn = false }"))
        assertEquals("one place turns it on, one lets go", 2, Regex("""keepScreenOn\s*=""").findAll(screen).count())
        assertEquals("no other file of the screens holds the screen on", emptyList<String>(), ui().filter { it.first != "ui/freeup/FreeUpScreen.kt" && it.second.contains("keepScreenOn") }.map { it.first })
    }

    @Test
    fun theButtonsColumnDrawsThePrimaryLastWhenThePageSaysSo() {
        // Done is the accent of a clean result and the last of its buttons: with the flag ignored it would be drawn first, or not at all.
        val screen = ui().single { it.first == "ui/freeup/FreeUpScreen.kt" }.second
        val fn = screen.indexOf("private fun ButtonsColumn(")
        assertTrue("ButtonsColumn exists", fn > 0)
        val column = screen.substring(fn, SourceScan.close(screen, screen.indexOf('{', fn)))
        val first = column.indexOf("if (!b.primaryLast) b.primary?.let { PrimaryButton(it, onAction) }")
        val others = column.indexOf("for (a in b.secondary)")
        val last = column.indexOf("if (b.primaryLast) b.primary?.let { PrimaryButton(it, onAction) }")
        assertTrue("the primary is drawn first unless it is last", first in 0 until others)
        assertTrue("and last when it is", others in 0 until last)
        assertEquals("one draw each way, so the primary is never drawn twice", 2, Regex("""PrimaryButton\(it, onAction\)""").findAll(column).count())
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
        // The kit's dialog, not Material's: the one the rest of the app uses, with the same two ways out.
        val imports = ui().flatMap { (rel, text) -> Regex("""^import\s+(\S*AlertDialog)\s*$""", RegexOption.MULTILINE).findAll(text).map { rel to it.groupValues[1] }.toList() }
        assertEquals(listOf("ui/freeup/FreeUpScreen.kt" to "com.markfoundry.gallery.ui.components.dot.AlertDialog"), imports)
        assertEquals("one dialog in all of Free up space", 1, ui().sumOf { (_, text) -> Regex("""(?<![\w.])AlertDialog\(""").findAll(text).count() })
        // Nothing to tick to agree, in any file: the only tick boxes are the folders of a choice (one place, no agreement in it) and no
        // text of the confirm is a switch or a box.
        val ticks = ui().flatMap { (rel, text) -> Regex("""\b(Checkbox|Switch|SettingSwitch|TriStateCheckbox|RadioButton)\(""").findAll(text).map { "$rel: ${it.groupValues[1]}" }.toList() }.sorted()
        assertEquals(listOf("ui/freeup/FreeUpChoices.kt: Checkbox", "ui/freeup/FreeUpChoices.kt: SettingSwitch"), ticks)
        val choices = ui().single { it.first == "ui/freeup/FreeUpChoices.kt" }.second
        val sheet = choices.substring(choices.indexOf("fun FreeUpFoldersSheet"), choices.indexOf("fun NoMatchSheet"))
        assertEquals("the one Checkbox is a folder of the choices", 1, Regex("""\bCheckbox\(""").findAll(sheet).count())
        val keep = choices.substring(choices.indexOf("private fun KeepRow"), choices.indexOf("fun FreeUpFoldersSheet"))
        assertEquals("the one switch keeps favourites or private folders (it is on by default)", 1, Regex("""\bSettingSwitch\(""").findAll(keep).count())
        val confirmWords = ui().flatMap { (rel, text) -> Regex("""(?i)i understand|i agree|don't ask again|do not ask again""").findAll(text).map { "$rel: ${it.value}" }.toList() }
        assertEquals(emptyList<String>(), confirmWords)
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
            Regex("""(?<![\w.])(?:actions|from)\.(\w+)""").findAll(text).map { "$rel: ${it.groupValues[1]}" }.toList()
        }
        assertEquals(listOf("ui/freeup/FreeUpHost.kt: freeUpRequests"), uses)
    }

    @Test
    fun theHarnessIsDebugOnly() {
        val main = File("src/main")
        val inMain = main.walkTopDown().filter { it.isFile && "FreeUpHarness" in it.readText() || it.isFile && "FreeUpScenarios" in it.name }.map { it.name }.toList()
        assertEquals("the harness and its fakes are not in the release:", emptyList<String>(), inMain)
        assertTrue(File("src/debug/kotlin/com/markfoundry/gallery/FreeUpHarnessActivity.kt").isFile)
        // Only adb's shell holds DUMP, so no other app can start the harness (it is exported for adb).
        val manifest = File("src/debug/AndroidManifest.xml").readText()
        val activity = Regex("""<activity\s[^>]*?android:name="\.FreeUpHarnessActivity"[^>]*?/>""", RegexOption.DOT_MATCHES_ALL).find(manifest)?.value
        assertTrue("the harness is declared", activity != null)
        assertTrue("and needs DUMP", activity!!.contains("""android:permission="android.permission.DUMP""""))
        assertFalse("the main manifest does not declare it", File("src/main/AndroidManifest.xml").readText().contains("FreeUpHarness"))
    }

    @Test
    fun theCheckNotificationsOpenTheFreeUpScreen() {
        // One tap target serves the ongoing and the done notification (4126, 4127): it names the route, which is the route table's.
        val worker = SourceScan.code(File(SourceScan.main, "freeup/FreeUpWorker.kt"))
        assertEquals(1, Regex("""PendingIntent\.getActivity\(context, 4, AppLaunch\.intent\(context, AppLaunch\.ROUTE_FREEUP\)""").findAll(worker).count())
        assertEquals(2, Regex("""\.setContentIntent\(open\)""").findAll(worker).count())
    }

    @Test
    fun leavingTheScreenOrTheAppStopsAMoveButATurnDoesNot() {
        val screen = ui().single { it.first == "ui/freeup/FreeUpScreen.kt" }.second
        // The top bar's arrow is the system Back: the controller stops a move after its batch or leaves it to the screen.
        assertTrue(screen.contains("val back = { if (!controller.back()) onBack() }"))
        assertTrue(screen.contains("PushedTopBar(FreeUpText.TITLE, back, scroll)"))
        assertTrue(screen.contains("BackHandler(enabled = page.step == FreeUpStep.MOVING) { controller.back() }"))
        // Leaving the app, and leaving by the tab bar (the screen goes), ask the stop; recreating the activity does not.
        assertTrue(screen.contains("LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (activity?.isChangingConfigurations != true) controller.requestStop() }"))
        assertTrue(screen.contains("DisposableEffect(controller) { onDispose { if (activity?.isChangingConfigurations != true) controller.requestStop() } }"))
    }

    @Test
    fun noNameOfAPhotoOrAFolderIsCutShort() {
        // A long name wraps: an ellipsis would hide which photo or folder it is, on the screens that move or free them.
        val cut = ui().flatMap { (rel, text) -> Regex("""maxLines\s*=\s*1\b|TextOverflow\.(Ellipsis|Clip)""").findAll(text).map { "$rel: ${it.value}" }.toList() }
        assertEquals(emptyList<String>(), cut)
    }

    @Test
    fun everyWayToFreeUpSpaceAndItsListOpensThemOnce() {
        // A double tap on a card or a button must not push the screen twice (the Back button would then show the same screen again).
        val root = SourceScan.code(File(SourceScan.main, "ui/AppRoot.kt"))
        val calls = Regex("""nav\.navigate\(Route\.(FREEUP|FREED)\)([^\n]{0,40})""").findAll(root).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertTrue("the routes are opened from somewhere", calls.size >= 3)
        for ((route, rest) in calls) assertTrue("$route: $rest", rest.trimStart().startsWith("{ launchSingleTop = true }"))
    }

    @Test
    fun theBackUpPageSaysTakingPhotosOffThePhoneIsAnotherStepAndLeadsToItOnlyForADrive() {
        val page = SourceScan.code(File(SourceScan.main, "ui/backup/BackupEntry.kt"))
        // The backup never deletes, and the page no longer says the app never does (Free up space moves photos to Trash).
        assertFalse("the app is not said to never delete", Regex("""\$\{AppInfo\.NAME\} never deletes""").containsMatchIn(page))
        assertTrue("the privacy text names the separate step for a drive and for a bucket", Regex("""Utilities > Cleanup > Free up space""").findAll(page).count() >= 2)
        assertTrue("the row is there, under a drive destination that Free up space can work with (FreeUpRowTest)", Regex("""if \(FreeUpRow\.shown\(config\)\) \{\s*item\(key = "freeup"\)""").containsMatchIn(page))
        assertTrue(page.contains("title = FreeUpText.TITLE") && page.contains("onClick = onOpenFreeUp"))
    }

    @Test
    fun theWayToTrashFromTheScreensOpensItOnce() {
        val root = SourceScan.code(File(SourceScan.main, "ui/AppRoot.kt"))
        val opens = Regex("""onOpenTrash = \{ nav\.navigate\("collection/\$\{CollectionKind\.TRASH\.name\}"\)([^\n]{0,40})""").findAll(root).map { it.groupValues[1] }.toList()
        assertTrue("Free up space and Freed up both open Trash", opens.size >= 2)
        for (rest in opens) assertTrue(rest, rest.trimStart().startsWith("{ launchSingleTop = true }"))
    }

    @Test
    fun theWaitForABackupReadsOnlyWhileTheScreenIsInFront() {
        val screen = ui().single { it.first == "ui/freeup/FreeUpScreen.kt" }.second
        assertTrue("the loop asks the screen being in front", Regex("""while \(waiting && inFront\)""").containsMatchIn(screen))
        assertFalse("and never loops on the wait alone", Regex("""while \(waiting\)""").containsMatchIn(screen))
        assertTrue("the flag follows the lifecycle", screen.contains("inFront = true") && screen.contains("inFront = false"))
        // The pause line of a check is not shown on the page of a move.
        assertTrue(screen.contains("showPause = ui.move == null"))
    }

    @Test
    fun aScreenReaderIsNeverLeftAtAnOldCountOfAMove() {
        val screen = ui().single { it.first == "ui/freeup/FreeUpScreen.kt" }.second
        // A count that came inside the gap is said when the gap is over: the screen waits it out and then says the line as it is.
        assertTrue(screen.contains("delay(ProgressSpeech.untilNextMs(lastAt, now) ?: return@LaunchedEffect)"))
    }

    @Test
    fun theHostHandsOverAndReleasesTheShellsRequestsWithAHoldOfItsOwnPerComposition() {
        // The behaviour is in RequestHolderTest; this pins that the host and its Composable use it the way that test drives it.
        val host = ui().single { it.first == "ui/freeup/FreeUpHost.kt" }.second
        assertTrue("one hold per composition and per set of actions", host.contains("remember(host, actions) { actions?.let { host.holdRequests(it) { owner.isChangingConfigurations } } }"))
        assertTrue("a release is told about a change of configuration", host.contains("owner.isChangingConfigurations"))
        assertTrue("the hold is let go by Compose forgetting or abandoning it, not by a committed effect only", host.contains("ShellHold(holder, from.freeUpRequests(), changingConfigurations)") && !host.contains("DisposableEffect"))
        assertTrue("the holder is told when a move runs", host.contains("RequestHolder { controller.ui.value.move != null }"))
        assertFalse("no request is compared with another: that is what cleared the live ones", host.contains("requestsFrom"))
        assertTrue("an engine call nobody caught is logged by class and does not end the app", host.contains("CoroutineExceptionHandler") && host.contains("javaClass.simpleName"))
        assertTrue("on the main thread, as the screen is; the engine moves its own work to IO", host.contains("SupervisorJob() + Dispatchers.Main.immediate"))
    }

    @Test
    fun aListThatCannotBeReadSaysNoTryAgainWhereThereIsNoButtonForIt() {
        // Freed up and the no-match sheet read Free up space's own record and offer no button: Freed up says to open the page again, the
        // sheet (which is not a page) says to close it and open it again.
        for ((name, words) in listOf("ui/freeup/FreedScreen.kt" to "COULD_NOT_READ_LIST", "ui/freeup/FreeUpChoices.kt" to "COULD_NOT_READ_SHEET")) {
            val src = ui().single { it.first == name }.second
            assertTrue(name, src.contains("FreeUpText.$words"))
            assertFalse(name, Regex("""COULD_NOT_READ\b(?!_)""").containsMatchIn(src))
        }
        for (words in listOf(FreeUpText.COULD_NOT_READ_LIST, FreeUpText.COULD_NOT_READ_SHEET)) {
            assertFalse(words.contains("Try again"))
            assertFalse(words.contains("backed-up"))
        }
        assertFalse(FreeUpText.COULD_NOT_READ_SHEET.contains("page"))
    }

    @Test
    fun theEngineIsReachedThroughTheHostAndTheCardOnly() {
        val users = ui().filter { Regex("""\bFreeUp\.engine\(""").containsMatchIn(it.second) }.map { it.first.substringAfterLast('/') }.sorted()
        assertEquals(listOf("FreeUpCard.kt", "FreeUpHost.kt"), users)
    }
}

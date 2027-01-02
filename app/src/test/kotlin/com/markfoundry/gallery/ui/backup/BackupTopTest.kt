package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.BackupWorkState
import com.markfoundry.gallery.backup.NotKnown
import com.markfoundry.gallery.ui.backup.BackupTop.Fix
import com.markfoundry.gallery.ui.backup.BackupTop.Kind
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The top card of the Backup page: one state at a time, one sentence for it, and at most one thing to do. */
class BackupTopTest {
    private val us = Locale.US
    private val idle = BackupWorkState()
    private val last = "Last backup: 24 Dec 2026, nothing new"

    private fun kind(
        isCloud: Boolean = true, hasKey: Boolean = true, allowed: Boolean = true, dest: DestState = DestState.CONNECTED,
        work: BackupWorkState = idle, counted: Boolean = true, held: Boolean = false, pending: Int = 0,
    ) = BackupTop.kind(isCloud, hasKey, allowed, dest, work, counted, held, pending)

    @Test
    fun aCountThatIsNotKnownIsNeitherStillCountingNorDone() {
        fun of(why: NotKnown, held: Boolean = false) = BackupTop.kind(true, true, true, DestState.CONNECTED, idle, true, held, 0, why)
        assertEquals(Kind.NOT_KNOWN, of(NotKnown.LOST_LIST))
        assertTrue("a run rewrites a damaged list", BackupTop.offersBackUp(Kind.NOT_KNOWN) && BackupTop.primary(Kind.NOT_KNOWN))
        assertEquals("Could not check what is backed up", BackupTop.headline(Kind.NOT_KNOWN, 0, false))
        assertEquals("no run can start without the library", Kind.UNUSABLE, of(NotKnown.LIBRARY))
        assertFalse(BackupTop.offersBackUp(Kind.UNUSABLE))
        assertEquals(CloudText.FORMAT_UNAVAILABLE_TITLE, BackupTop.headline(Kind.UNUSABLE, 0, false))
        assertEquals(CloudText.FORMAT_UNAVAILABLE_BODY, BackupTop.detail(Kind.UNUSABLE, 0, "x"))
        assertEquals(Kind.VAULT, of(NotKnown.LOST_LIST, held = true))
    }

    @Test
    fun aDriveWhoseBackupCannotBeUsedSaysNothingOfTheCloud() {
        val kind = BackupTop.kind(false, false, false, DestState.CONNECTED, idle, true, false, 0, NotKnown.LIBRARY)
        assertEquals(Kind.DRIVE_UNUSABLE, kind)
        assertFalse(BackupTop.offersBackUp(kind))
        val words = BackupTop.headline(kind, 0, false) + ". " + BackupTop.detail(kind, 0, "x")
        assertEquals("Backup cannot be used right now. Restart the app and try again.", words)
    }

    @Test
    fun aRunThatGoesSaysHowFarItIs() {
        val w = BackupWorkState(running = true, done = 12, total = 42, bytesDone = 40_000_000, bytesTotal = 1_200_000_000)
        assertEquals(Kind.RUNNING, kind(work = w, pending = 30))
        assertEquals("Backing up 12 of 42", BackupTop.running(w, us))
        assertEquals("40.0 MB of 1.2 GB", BackupTop.runningDetail(w, us))
        assertFalse("Stop is its button, not Back up now", BackupTop.offersBackUp(Kind.RUNNING))
        assertNull(BackupTop.fix(Kind.RUNNING))
    }

    @Test
    fun workThatWaitsIsItsOwnStateEvenWhenSomethingElseIsWrong() {
        // Its Stop must stay in reach: a waiting run wins over a missing key or a switch that is off.
        assertEquals(Kind.WAITING, kind(work = BackupWorkState(queued = true), hasKey = false, allowed = false))
        assertEquals("Waiting for Wi-Fi and the charger", BackupPageText.cloudQueuedLine(0, 0, 1_000, chargingOnly = true))
        assertEquals("", BackupTop.next(Kind.WAITING, isCloud = true, auto = true))
    }

    @Test
    fun aMissingKeyHasOneButtonThatSetsItUpAgain() {
        assertEquals(Kind.KEY_MISSING, kind(hasKey = false, dest = DestState.NO_ACCESS))
        assertEquals("The key is missing on this phone", BackupTop.headline(Kind.KEY_MISSING, 3, false, us))
        // The setup refuses a key file that does not open, so the words say what comes before it.
        val detail = BackupTop.detail(Kind.KEY_MISSING, 3, last, us)
        assertTrue(detail, detail.indexOf("restart the phone") in 0 until detail.indexOf("set up this cloud again") && "Stop using" in detail)
        assertEquals(Fix.SET_UP, BackupTop.fix(Kind.KEY_MISSING))
        assertFalse(BackupTop.offersBackUp(Kind.KEY_MISSING))
    }

    @Test
    fun aCloudThatIsNotAllowedSaysTheBackupIsOffAndOffersToTurnItOn() {
        assertEquals(Kind.OFF, kind(allowed = false, dest = DestState.NO_ACCESS, pending = 9))
        assertEquals("Backup is off", BackupTop.headline(Kind.OFF, 9, false, us))
        assertEquals("Nothing is sent or read until you turn it on.", BackupTop.detail(Kind.OFF, 9, last, us))
        assertEquals(Fix.TURN_ON, BackupTop.fix(Kind.OFF))
        assertEquals("Turn on", Fix.TURN_ON.label)
        // The button opens the same question the switch does: it never allows by itself.
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        assertTrue(page.contains("onTurnOn = { allowAsk = true },"))
    }

    @Test
    fun aDriveThatCanNoLongerBeWrittenToIsChosenAgain() {
        assertEquals(Kind.NO_ACCESS, kind(isCloud = false, dest = DestState.NO_ACCESS))
        assertEquals("Cannot write to this drive any more", BackupTop.headline(Kind.NO_ACCESS, 0, false, us))
        assertEquals(Fix.CHOOSE, BackupTop.fix(Kind.NO_ACCESS))
    }

    @Test
    fun aDriveThatIsNotPluggedInSaysSoAndHasNoButton() {
        assertEquals(Kind.NOT_CONNECTED, kind(isCloud = false, dest = DestState.NOT_CONNECTED, pending = 42))
        assertEquals("Drive not connected", BackupTop.headline(Kind.NOT_CONNECTED, 42, false, us))
        assertEquals("42 items to back up. Plug it in to back up.", BackupTop.detail(Kind.NOT_CONNECTED, 42, last, us))
        assertEquals("Plug it in to back up.", BackupTop.detail(Kind.NOT_CONNECTED, 0, last, us))
        assertNull(BackupTop.fix(Kind.NOT_CONNECTED))
        assertFalse(BackupTop.offersBackUp(Kind.NOT_CONNECTED))
    }

    @Test
    fun untilThePageHasCountedItSaysItIsCheckingAndOffersNothing() {
        assertEquals(Kind.CHECKING, kind(counted = false))
        assertEquals("a drive that is still looked at", Kind.CHECKING, kind(isCloud = false, dest = DestState.CHECKING))
        assertEquals("Checking what is backed up", BackupTop.headline(Kind.CHECKING, 0, false, us))
        assertEquals("", BackupTop.detail(Kind.CHECKING, 0, last, us))
        assertFalse(BackupTop.offersBackUp(Kind.CHECKING))
    }

    @Test
    fun theVaultHoldIsSaidInTheVaultsOwnWords() {
        assertEquals(Kind.VAULT, kind(held = true, pending = 5))
        assertEquals(BackupMessages.VAULT_FIRST, BackupTop.headline(Kind.VAULT, 5, false, us))
        assertEquals("Nothing is copied until then.", BackupTop.detail(Kind.VAULT, 5, last, us))
        assertFalse(BackupTop.offersBackUp(Kind.VAULT))
    }

    @Test
    fun filesThatWaitAreCountedWithTheMainButton() {
        assertEquals(Kind.TO_DO, kind(pending = 42))
        assertEquals("42 items to back up", BackupTop.headline(Kind.TO_DO, 42, false, us))
        assertEquals("1 item to back up", BackupTop.headline(Kind.TO_DO, 1, false, us))
        assertEquals(last, BackupTop.detail(Kind.TO_DO, 42, last, us))
        assertTrue(BackupTop.offersBackUp(Kind.TO_DO) && BackupTop.primary(Kind.TO_DO))
        assertNull(BackupTop.fix(Kind.TO_DO))
    }

    @Test
    fun nothingLeftSaysSoAndTheButtonIsAQuietOne() {
        assertEquals(Kind.DONE, kind(pending = 0))
        assertEquals("Everything is backed up", BackupTop.headline(Kind.DONE, 0, false, us))
        assertTrue("with only some photos visible it speaks of those", BackupTop.headline(Kind.DONE, 0, true, us).endsWith("can see are backed up"))
        assertTrue(BackupTop.offersBackUp(Kind.DONE))
        assertFalse(BackupTop.primary(Kind.DONE))
    }

    @Test
    fun whatHappensNextIsSaidOnlyWhileNothingRunsOrWaits() {
        assertEquals("Next: by itself, while charging on Wi-Fi.", BackupTop.next(Kind.TO_DO, isCloud = true, auto = true))
        assertEquals("Starts only when you tap Back up now.", BackupTop.next(Kind.DONE, isCloud = true, auto = false))
        assertEquals("Next: when you open the app with the drive plugged in.", BackupTop.next(Kind.DONE, isCloud = false, auto = true))
        assertEquals("Starts only when you tap Back up now.", BackupTop.next(Kind.TO_DO, isCloud = false, auto = false))
        for (k in Kind.entries - setOf(Kind.TO_DO, Kind.DONE)) assertEquals(k.name, "", BackupTop.next(k, isCloud = true, auto = true))
    }

    @Test
    fun everyStateHasAtMostOneThingToDo() {
        for (k in Kind.entries) assertFalse(k.name, BackupTop.offersBackUp(k) && BackupTop.fix(k) != null)
        for (k in Kind.entries) for (w in listOf(BackupTop.headline(k, 2, false, us), BackupTop.detail(k, 2, last, us))) {
            assertFalse(w, Regex("""(?i)\b(bucket|unmetered|ledger|checksum|batch)\b""").containsMatchIn(w) || '\u2014' in w)
        }
    }

    @Test
    fun theCountNeverGoesBackWhenALongBackupStartsItsNextTurn() {
        val p = RunProgress()
        // Turn one: 400 of 1,000. Turn two counts only what is left, from 0.
        val one = p.show(BackupWorkState(running = true, done = 400, total = 1_000, bytesDone = 4_000, bytesTotal = 10_000))
        assertEquals(400 to 1_000, one.done to one.total)
        val f1 = p.fraction(one)
        assertEquals(0.4f, f1, 0.001f)
        // Between the turns the work only waits: the count stays.
        val gap = p.show(BackupWorkState(queued = true))
        assertEquals(400 to 1_000, gap.done to gap.total)
        assertEquals(f1, p.fraction(gap), 0f)
        val two = p.show(BackupWorkState(running = true, done = 0, total = 600, bytesDone = 0, bytesTotal = 6_000))
        assertEquals("the same place, not 0 of 600", 400 to 1_000, two.done to two.total)
        assertEquals(4_000L to 10_000L, two.bytesDone to two.bytesTotal)
        assertEquals(f1, p.fraction(two), 0f)
        val later = p.show(BackupWorkState(running = true, done = 150, total = 600, bytesDone = 1_500, bytesTotal = 6_000))
        assertEquals(550 to 1_000, later.done to later.total)
        assertTrue(p.fraction(later) > f1)
        assertEquals("Backing up 550 of 1,000", BackupTop.running(later, us))
    }

    @Test
    fun aTurnThatWasNotSeenFromItsStartStillNeverShowsLess() {
        val p = RunProgress()
        val one = p.show(BackupWorkState(running = true, done = 400, total = 1_000))
        val f1 = p.fraction(one)
        // The page first hears of turn two when it is past where turn one stopped: nothing went down, so nothing is added.
        val two = p.show(BackupWorkState(running = true, done = 450, total = 600))
        assertTrue(two.done >= one.done && two.total >= two.done)
        assertTrue(p.fraction(two) >= f1)
    }

    @Test
    fun theBarStaysWhereItWasWhenMoreFilesArriveBetweenTwoTurns() {
        val p = RunProgress()
        val f1 = p.fraction(p.show(BackupWorkState(running = true, done = 400, total = 1_000)))
        // New photos arrived: the next turn has more left than the first one had. The total grows, the bar does not fall.
        val two = p.show(BackupWorkState(running = true, done = 0, total = 900))
        assertEquals(400 to 1_300, two.done to two.total)
        assertEquals(f1, p.fraction(two), 0f)
    }

    @Test
    fun theProgressStartsOverWhenNoWorkIsLeftAndTheRunsOwnCountsAreNotChanged() {
        val p = RunProgress()
        val real = BackupWorkState(running = true, done = 9, total = 10)
        p.show(real)
        assertEquals("the state it was given is as it was", 9 to 10, real.done to real.total)
        assertEquals(idle, p.show(idle))
        assertEquals(0f, p.fraction(idle), 0f)
        val fresh = p.show(BackupWorkState(running = true, done = 1, total = 10))
        assertEquals(1 to 10, fresh.done to fresh.total)
        assertEquals(0.1f, p.fraction(fresh), 0.001f)
        // The card keeps one for as long as the page is open, and draws the bar from it.
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        assertTrue(page.contains("val progress = remember { RunProgress() }") && page.contains("val shown = progress.show(work)") && page.contains("val fraction = progress.fraction(shown)"))
        assertFalse("never the turn's own fraction", page.contains("BackupPageText.fraction(work)"))
    }

    @Test
    fun thePageIsCalledBackupAndItsLongWordsAreBehindOneRow() {
        assertEquals("Backup", BackupPageText.TITLE)
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        assertTrue(page.contains("PushedTopBar(BackupPageText.TITLE, onBack, scroll)"))
        assertTrue(page.contains("DetailsSheet(BackupPageText.HOW_TITLE, onDismiss = { how = false })"))
        // Nothing chosen: the sheet says in full what the card says in a line.
        val none = BackupPageText.how(chosen = false, isCloud = false, autoOn = false, mobileOn = false, mobileAllowed = false, mobileLimitBytes = 0, makerSteps = null, locale = us)
        assertTrue(none.single().second.contains("reads every copy back to check it") && none.single().second.contains("never deletes anything from this phone"))
        assertTrue(BackupPageText.CHOOSE_LINE.contains("never deletes anything from this phone"))
        // A cloud: when it runs, mobile data, a phone maker's steps, and what Stop using forgets.
        val cloud = BackupPageText.how(chosen = true, isCloud = true, autoOn = true, mobileOn = false, mobileAllowed = false, mobileLimitBytes = 0, makerSteps = "steps", locale = us)
        assertEquals(listOf(BackupPageText.WHEN_GROUP, BackupPageText.MOBILE_GROUP, KeepGoing.TITLE, CloudText.FORGET_TITLE), cloud.map { it.first })
        assertEquals(CloudText.FORGET_SUMMARY, cloud.last().second)
        assertEquals("a drive has only the page's own last section", emptyList<Pair<String, String>>(), BackupPageText.how(true, false, false, false, false, 0, null, us))
        // The groups, in the order of the page.
        val labels = listOf("WHEN_GROUP", "MOBILE_GROUP", "FOLDERS_GROUP", "CLOUD_GROUP", "MORE_GROUP").map { page.indexOf("GroupLabel(BackupPageText.$it,") }
        assertTrue(labels.toString(), labels.all { it > 0 } && labels == labels.sorted())
        assertEquals(listOf("When it runs", "Mobile data", "Folders", "Your cloud"), listOf(BackupPageText.WHEN_GROUP, BackupPageText.MOBILE_GROUP, BackupPageText.FOLDERS_GROUP, BackupPageText.CLOUD_GROUP))
    }

    @Test
    fun stopUsingIsRedAloneAtTheFootAndItsQuestionConfirmsInRed() {
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        for (key in listOf("cloud-forget", "forget")) {
            val row = page.substringAfter("item(key = \"$key\")").substringBefore("item(key =").substringBefore("\n    if (how)")
            assertTrue("$key: $row", row.contains("destructive = true") && row.contains("segmentShape(0, 1)") && row.contains("forget = true"))
            assertTrue("after every other row", page.indexOf("item(key = \"$key\")") > page.indexOf("item(key = \"privacy\")"))
        }
        val ask = page.substringAfter("if (forget) {")
        assertTrue(ask.substringAfter("confirmButton = {").substringBefore("dismissButton = {").contains("ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)"))
        assertEquals("What is in your cloud stays there.", CloudText.FORGET_LINE)
        assertTrue(CloudText.FORGET_LINE in CloudText.FORGET_SUMMARY)
    }

    @Test
    fun filesDeletedFromTheCloudAreSaidWithTheCountAndNeverCalledBackedUp() {
        // Nothing waits, and two files are left out because they were deleted from the cloud: not "Everything is backed up".
        assertEquals(Kind.DONE, kind(pending = 0))
        assertEquals("Everything else is backed up", BackupTop.headline(Kind.DONE, 0, false, us, removed = 2))
        assertEquals("2 files were deleted from your cloud and are left out.", BackupTop.removed(Kind.DONE, 2, us))
        assertEquals("Everything is backed up", BackupTop.headline(Kind.DONE, 0, false, us, removed = 0))
        assertEquals("", BackupTop.removed(Kind.DONE, 0, us))
        // With files that wait too, the line is still said on its own.
        assertEquals("42 items to back up", BackupTop.headline(Kind.TO_DO, 42, false, us, removed = 1))
        assertEquals("1 file was deleted from your cloud and is left out.", BackupTop.removed(Kind.TO_DO, 1, us))
        // A state that says no count says nothing of them.
        for (k in Kind.entries - setOf(Kind.TO_DO, Kind.DONE)) assertEquals(k.name, "", BackupTop.removed(k, 2, us))
        // The page gives the card the count of the files left out, in the headline and in a line of its own.
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        assertTrue(page.contains("BackupTop.headline(kind, overview?.pending ?: 0, overview?.partial == true, removed = overview?.removed ?: 0),"))
        assertTrue(page.contains("listOf(BackupTop.removed(kind, overview?.removed ?: 0), BackupTop.detail("))
        assertFalse("no headline is made without it", page.contains("BackupPageText.pending(overview.pending"))
    }
}

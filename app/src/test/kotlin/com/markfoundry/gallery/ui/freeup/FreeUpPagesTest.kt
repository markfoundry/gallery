package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpTrashText
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.KeptReason
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every step of the flow of design 2.3 and every empty and failure state of 2.4, worked out from what the engine says (the way the
 * screens rebuild after Back, a rotation or a killed process).
 */
class FreeUpPagesTest {
    private fun page(ui: FreeUpUi) = FreeUpPages.of(ui, US, UTC)

    private fun FreeUpPage.notes() = blocks.filterIsInstance<FreeUpBlock.Note>()

    private fun FreeUpPage.texts() = blocks.filterIsInstance<FreeUpBlock.Text>().map { it.text }

    private fun FreeUpPage.buttons() = blocks.filterIsInstance<FreeUpBlock.Buttons>().singleOrNull()

    private fun FreeUpPage.actions(): List<FreeUpAction> =
        blocks.flatMap { b ->
            when (b) {
                is FreeUpBlock.Buttons -> listOfNotNull(b.primary) + b.secondary
                is FreeUpBlock.Note -> b.actions
                else -> emptyList()
            }
        }.map { it.action }

    /** Every sentence on the page, for the sweeps. */
    private fun FreeUpPage.everyText(): List<String> = blocks.flatMap { b ->
        when (b) {
            is FreeUpBlock.Headline -> listOfNotNull(b.big, b.sub)
            is FreeUpBlock.Text -> listOf(b.text)
            is FreeUpBlock.Note -> listOf(b.text) + b.actions.map { it.label }
            is FreeUpBlock.Stays -> b.rows
            is FreeUpBlock.Kept -> listOf(b.title) + b.rows.map { it.label }
            is FreeUpBlock.Progress -> listOfNotNull(b.line, b.sub)
            is FreeUpBlock.Buttons -> (listOfNotNull(b.primary) + b.secondary).map { it.label }
            FreeUpBlock.Choices -> emptyList()
        }
    } + listOfNotNull(confirm?.title, confirm?.text, confirm?.confirm?.label, confirm?.cancel?.label)

    // ---- Which step ----

    @Test
    fun beforeTheFirstReadItIsLoadingAndNothingElse() {
        assertEquals(FreeUpStep.LOADING, FreeUpPages.stepOf(FreeUpUi()))
        assertEquals(emptyList<FreeUpBlock>(), page(FreeUpUi()).blocks)
    }

    @Test
    fun theStepComesFromTheEnginesNumbers() {
        assertEquals(FreeUpStep.CHOOSE, FreeUpPages.stepOf(loaded()))
        assertEquals(FreeUpStep.CHECKING, FreeUpPages.stepOf(loaded(check = checking())))
        assertEquals(FreeUpStep.CHECKING, FreeUpPages.stepOf(loaded().copy(starting = true)))
        assertEquals(FreeUpStep.READY, FreeUpPages.stepOf(loaded(summary = aSummary(verified = 9_790, verifiedBytes = 41_000_000_000L))))
        assertEquals(FreeUpStep.READY, FreeUpPages.stepOf(loaded(summary = aSummary(noMatch = mapOf(FreeUpWhy.COPY_MISSING to 3)))))
        assertEquals(FreeUpStep.BLOCKED, FreeUpPages.stepOf(loaded(refusal = FreeUpRefusal.NOT_CONNECTED)))
        assertEquals(FreeUpStep.BLOCKED, FreeUpPages.stepOf(loaded(offer = null)))
        assertEquals(FreeUpStep.MOVING, FreeUpPages.stepOf(loaded(summary = aSummary(verified = 5)).copy(move = MoveRun(0, 5))))
        assertEquals(FreeUpStep.RESULT, FreeUpPages.stepOf(loaded().copy(result = MoveResult(MoveEnd.DONE, moved = 1))))
    }

    @Test
    fun aMoveInThisProcessWinsOverEverythingAndAResultOverARefusal() {
        val moving = loaded(refusal = FreeUpRefusal.NOT_CONNECTED, check = checking()).copy(move = MoveRun(1, 5), result = MoveResult(MoveEnd.DONE, moved = 1))
        assertEquals(FreeUpStep.MOVING, FreeUpPages.stepOf(moving))
        assertEquals(FreeUpStep.RESULT, FreeUpPages.stepOf(loaded(refusal = FreeUpRefusal.NOT_CONNECTED).copy(result = MoveResult(MoveEnd.DONE, moved = 1))))
    }

    @Test
    fun aStaleFinishedCheckDoesNotHideChoose() {
        // WorkManager keeps the output of a check that ended long ago: it says how it ended, it never says "checking".
        for (end in CheckEnd.entries) {
            val step = FreeUpPages.stepOf(loaded(check = FreeUpCheckState(lastEnd = end)))
            assertEquals("$end", FreeUpStep.CHOOSE, step)
        }
    }

    @Test
    fun goingBackToChooseFromReadyKeepsTheCheckedCopies() {
        val ready = loaded(summary = aSummary(verified = 10, verifiedBytes = 1_000))
        assertEquals(FreeUpStep.READY, FreeUpPages.stepOf(ready))
        val choosing = ready.copy(choosing = true)
        assertEquals(FreeUpStep.CHOOSE, FreeUpPages.stepOf(choosing))
        val p = page(choosing)
        assertTrue(p.actions().contains(FreeUpAction.SEE_CHECKED))
        assertTrue(p.notes().first { it.actions.any { a -> a.action == FreeUpAction.SEE_CHECKED } }.text.startsWith("10 copies already checked."))
    }

    // ---- Choose ----

    @Test
    fun chooseShowsTheNumbersTheParagraphsTheChoicesAndWhatStays() {
        val p = page(loaded())
        assertEquals(FreeUpStep.CHOOSE, p.step)
        val headline = p.blocks.filterIsInstance<FreeUpBlock.Headline>().single()
        assertEquals("41.2 GB", headline.big)
        assertEquals("9,812 photos and videos to check, backed up on $DRIVE", headline.sub)
        assertTrue(p.texts().contains(FreeUpText.explain(DRIVE)))
        assertTrue(p.texts().contains(FreeUpText.onlyCopy(DRIVE)))
        assertTrue(p.texts().contains(FreeUpText.cardNote(DRIVE)))
        // The only copy and the memory card are what can be lost: neither is drawn quieter than the text around them.
        for (said in listOf(FreeUpText.onlyCopy(DRIVE), FreeUpText.cardNote(DRIVE))) {
            assertFalse(said, p.blocks.filterIsInstance<FreeUpBlock.Text>().single { it.text == said }.quiet)
        }
        // One promise is in view; the longer words are the page's still, drawn behind its "How it works" row.
        val inView = p.blocks.filterIsInstance<FreeUpBlock.Text>().filterNot { it.detail }.map { it.text }
        assertEquals(listOf(FreeUpText.PROMISE), inView)
        val behind = p.blocks.filterIsInstance<FreeUpBlock.Text>().filter { it.detail }.map { it.text }
        assertEquals(listOf(FreeUpText.explain(DRIVE), FreeUpText.onlyCopy(DRIVE), FreeUpText.cardNote(DRIVE), FreeUpText.ALWAYS_KEPT, FreeUpText.CHECK_NOTE), behind)
        assertTrue(p.blocks.contains(FreeUpBlock.Choices))
        assertEquals(listOf("1,340 from the last 30 days", "212 favourites"), p.blocks.filterIsInstance<FreeUpBlock.Stays>().single().rows)
        assertEquals(FreeUpAction.CHECK, p.buttons()!!.primary!!.action)
        assertEquals("Check 9,812 copies", p.buttons()!!.primary!!.label)
        assertTrue(p.texts().contains(FreeUpText.CHECK_NOTE))
    }

    @Test
    fun theKeptRowsAreOnlyThoseThatAreNotZeroAndInTheEnginesOrder() {
        val kept = KeptReason.entries.associateWith { 0 } + mapOf(KeptReason.PRIVATE_FOLDER to 41, KeptReason.NOT_BACKED_UP_AS_NOW to 18, KeptReason.CHANGED_TODAY to 7)
        val rows = page(loaded(offer = anOffer(kept = kept))).blocks.filterIsInstance<FreeUpBlock.Stays>().single().rows
        assertEquals(listOf("7 changed in the last day", "18 not backed up as they are now", "41 in private folders"), rows)
        assertTrue(page(loaded(offer = anOffer(kept = emptyMap()))).blocks.none { it is FreeUpBlock.Stays })
    }

    @Test
    fun theKeptRowsFollowTheAgeTheUserChose() {
        val p = page(loaded(options = com.markfoundry.gallery.freeup.FreeUpOptions(ageDays = 90)))
        assertEquals("1,340 from the last 90 days", p.blocks.filterIsInstance<FreeUpBlock.Stays>().single().rows.first())
    }

    @Test
    fun theAgeIsNeverShownUnderAWeek() {
        val p = page(loaded(options = com.markfoundry.gallery.freeup.FreeUpOptions(ageDays = 1)))
        assertEquals("1,340 from the last 7 days", p.blocks.filterIsInstance<FreeUpBlock.Stays>().single().rows.first())
    }

    @Test
    fun nothingEligibleSaysWhyAndKeepsTheChoicesButHasNoCheckButton() {
        val p = page(loaded(offer = anOffer(count = 0, bytes = 0, kept = mapOf(KeptReason.RECENT to 3, KeptReason.FAVOURITE to 1))))
        assertEquals(FreeUpStep.CHOOSE, p.step)
        assertTrue(p.texts().contains("Everything backed up is from the last 30 days or a favourite."))
        assertTrue(p.blocks.contains(FreeUpBlock.Choices))
        assertNull(p.buttons())
        assertTrue(p.blocks.none { it is FreeUpBlock.Headline })
    }

    @Test
    fun nothingBackedUpYetOffersToBackUp() {
        val p = page(loaded(offer = anOffer(count = 0, bytes = 0, backedUp = 0, kept = emptyMap())))
        assertEquals(listOf("Nothing is backed up on $DRIVE yet."), p.texts())
        assertEquals(FreeUpAction.BACK_UP_NOW, p.buttons()!!.primary!!.action)
        assertEquals("Back up now", p.buttons()!!.primary!!.label)
        assertFalse(p.blocks.contains(FreeUpBlock.Choices))
    }

    @Test
    fun everythingAlreadyFreedSaysSoAndOpensFreedUp() {
        val p = page(loaded(offer = anOffer(count = 0, bytes = 0, backedUp = 0, kept = emptyMap()), summary = aSummary(freed = 9_790, freedBytes = 41_000_000_000L)))
        assertTrue(p.texts().contains("Nothing more to free on $DRIVE."))
        // The note at the top opens Freed up: no second button for the same thing, and nothing to back up.
        assertEquals(listOf(FreeUpAction.FREED_UP), p.actions())
        assertNull(p.buttons())
        assertFalse(p.texts().any { it.contains("yet") })
    }

    @Test
    fun photosInTrashAreNotSaidToBeNotBackedUp() {
        // After a full move the library has nothing backed up in it: the items are in Trash, which is not "nothing is backed up yet".
        val p = page(loaded(offer = anOffer(count = 0, bytes = 0, backedUp = 0, kept = emptyMap()), summary = aSummary(inTrash = 9_790, inTrashBytes = 41_000_000_000L, trashEndsSec = 1_800_000_000L)))
        assertTrue(p.texts().contains("Nothing more to free on $DRIVE."))
        assertFalse(p.texts().any { it.contains("yet") })
        assertEquals("only the way to Trash, nothing to back up", listOf(FreeUpAction.OPEN_TRASH), p.actions())
    }

    @Test
    fun whatIsInTrashAndWhatWasFreedStandAtTheTop() {
        val p = page(loaded(summary = aSummary(inTrash = 5, inTrashBytes = 5_000_000_000L, trashEndsSec = 1_800_000_000L, freed = 9_790, freedBytes = 41_000_000_000L)))
        val notes = p.notes()
        assertEquals("5.0 GB of photos in Trash. To get that space now, delete those photos in Trash. Emptying Trash also deletes anything else in it. Android deletes those photos by itself from 15 Jan.", notes[0].text)
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), notes[0].actions.map { it.action })
        assertEquals("9,790 items freed, 41.0 GB. See what left this phone.", notes[1].text)
        assertEquals(listOf(FreeUpAction.FREED_UP), notes[1].actions.map { it.action })
        assertTrue("they come before the numbers", p.blocks.indexOf(notes[1]) < p.blocks.indexOfFirst { it is FreeUpBlock.Headline })
    }

    @Test
    fun theStandingNoteSaysNothingOfDeletingWhileAPutBackNoteSaysRestoreInTrashPutsThemBack() {
        val summary = aSummary(inTrash = 5, inTrashBytes = 5_000_000_000L, trashEndsSec = 1_800_000_000L)
        val stalled = PutBackNote("Put back 3 items.\n5 items are still in Trash. Restore in Trash puts them back.", "", 5, 0, inTrashAt = 5)
        val after = page(loaded(summary = summary).copy(putBack = stalled))
        val standing = after.notes().first { it.text.contains("in Trash.") && it.text.startsWith("5.0 GB") }
        assertEquals("5.0 GB of photos in Trash. Android deletes those photos by itself from 15 Jan.", standing.text)
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), standing.actions.map { it.action })
        assertTrue("one piece of advice for the same photos", after.texts().none { it.contains("delete those photos in Trash") })
        // Without a put back the way to delete is said, as before.
        assertTrue(page(loaded(summary = summary)).notes().first().text.contains("To get that space now, delete those photos in Trash."))
        // And on Ready, where a stalled put back also lands.
        val ready = page(loaded(summary = summary.copy(verified = 5, verifiedBytes = 5)).copy(putBack = stalled))
        assertTrue(ready.notes().none { it.text.contains("delete those photos in Trash") })
    }

    @Test
    fun aMoveThatMovedAndLeftChangedPhotosSaysPutThemBackDoesNotPutBackTheChangedOnes() {
        // Batch 1 was allowed and one photo changed (its Restore did not bring it back), batch 2 waited out and its Allow landed late.
        val r = MoveResult(MoveEnd.NO_ANSWER, moved = 200, movedBytes = 2_000, waiting = 200, changed = 1, batch = "m1")
        val landed = page(loaded(summary = aSummary(inTrash = 400, inTrashBytes = 4_000, moving = 0)).copy(result = r, resultInTrash = 0))
        assertEquals(FreeUpText.changedAfterCheck(1, US), landed.notes().first().text)
        val line = landed.texts().single { it.startsWith("The ones that were waiting for Android") }
        assertEquals(FreeUpText.waitingSettled(1), line)
        assertTrue(line.contains("as they were moved"))
        assertTrue(line.endsWith("It does not put back the changed ones."))
        assertTrue(FreeUpAction.PUT_BACK in landed.actions())
        // The same without a changed photo: no sentence about them.
        val clean = page(loaded(summary = aSummary(inTrash = 400, inTrashBytes = 4_000, moving = 0)).copy(result = r.copy(changed = 0), resultInTrash = 0))
        assertTrue(clean.texts().none { it.contains("changed ones") })
        // A move that moved nothing before it waited out says it under the headline.
        val none = MoveResult(MoveEnd.NO_ANSWER, waiting = 200, changed = 1, batch = "m1")
        val settled = page(loaded(summary = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 0)).copy(result = none, resultInTrash = 0))
        assertEquals(FreeUpText.MAY_BE_IN_TRASH, settled.headline().big)
        assertEquals(FreeUpText.putBackFindsThem(1), settled.headline().sub)
        assertTrue(settled.headline().sub!!.endsWith("It does not put back the changed ones."))
    }

    @Test
    fun theWarningForChangedPhotosSaysThePhotosMayStillBeOnThePhoneAndNamesTheNextStart() {
        val r = MoveResult(MoveEnd.DONE, moved = 0, changed = 3, batch = "")
        val p = page(loaded(summary = aSummary(verified = 9_000, verifiedBytes = 1)).copy(result = r))
        val warning = p.notes().first()
        assertEquals(NoteTone.WARNING, warning.tone)
        assertTrue(warning.text.contains("They are on this phone, or in Trash if they could not be put back."))
        assertTrue(warning.text.contains("the next time ${AppInfo.NAME} opens"))
        // Nothing says any is in Trash: no Trash button leads, and the accent is Done.
        assertEquals(FreeUpAction.DONE, p.buttons()!!.primary!!.action)
    }

    @Test
    fun aMoveThatMovedNothingAndHasNoChangedPhotosPutsDoneAlone() {
        val p = page(loaded(summary = aSummary()).copy(result = MoveResult(MoveEnd.DONE, moved = 0, batch = "")))
        assertNull(p.buttons()!!.primary)
        assertFalse(p.buttons()!!.primaryLast)
    }

    @Test
    fun aMoveThatWasLeftHangingIsSaid() {
        val p = page(loaded(summary = aSummary(moving = 12)))
        assertTrue(p.notes().any { it.text == FreeUpText.stillMoving(12, US) })
        // Not while this very process is moving them.
        assertTrue(page(loaded(summary = aSummary(moving = 12)).copy(move = MoveRun(0, 12))).blocks.none { it is FreeUpBlock.Note })
    }

    @Test
    fun photosWaitingForAndroidAreCountedAndOfferTheWayToTrashOnceNotTwice() {
        fun trashButtons(ui: FreeUpUi) = page(ui).actions().count { it == FreeUpAction.OPEN_TRASH }
        // Only photos waiting: the note has the button.
        val alone = page(loaded(summary = aSummary(moving = 12)))
        assertEquals(FreeUpText.stillMoving(12, US), alone.notes().single().text)
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), alone.notes().single().actions.map { it.action })
        // Photos in Trash too: the Trash note has it, the waiting note has none.
        val both = loaded(summary = aSummary(moving = 12, inTrash = 5, inTrashBytes = 1))
        assertEquals(1, trashButtons(both))
        assertTrue(page(both).notes().first { it.text == FreeUpText.stillMoving(12, US) }.actions.isEmpty())
        // A put back note that names photos no longer in Trash leads there too: still one button.
        val note = PutBackNote("words", "", 0, 3, inTrashAt = 0, movingAt = 12)
        assertEquals(1, trashButtons(loaded(summary = aSummary(moving = 12)).copy(putBack = note)))
    }

    @Test
    fun theHowToForCopiesThatAreTooNewComesOnlyWhenSomeAreAndIsQuiet() {
        val some = page(loaded(offer = anOffer(kept = mapOf(KeptReason.COPY_JUST_WRITTEN to 64, KeptReason.RECENT to 3))))
        val how = some.blocks.filterIsInstance<FreeUpBlock.Text>().single { it.text == FreeUpText.recentCopiesHowTo(DRIVE) }
        assertTrue(how.quiet)
        assertTrue("it comes after the card of what stays", some.blocks.indexOf(how) > some.blocks.indexOfFirst { it is FreeUpBlock.Stays })
        assertTrue(some.blocks.filterIsInstance<FreeUpBlock.Stays>().single().rows.contains("64 backed up too recently to check"))
        val none = page(loaded(offer = anOffer(kept = mapOf(KeptReason.RECENT to 3))))
        assertTrue(none.blocks.filterIsInstance<FreeUpBlock.Text>().none { it.text == FreeUpText.recentCopiesHowTo(DRIVE) })
    }

    @Test
    fun aQueuedCheckHasAShortTitleAndSaysWhatItWaitsForUnderIt() {
        val queued = page(loaded(check = FreeUpCheckState(queued = true))).blocks.filterIsInstance<FreeUpBlock.Progress>().single()
        assertEquals("Waiting to start", queued.line)
        assertEquals("If a backup is running, the check starts after it.", queued.sub)
        // A check Android paused is not waiting for a backup, and a running one shows its bytes.
        val resuming = page(loaded(check = FreeUpCheckState(queued = true, lastEnd = CheckEnd.PAUSED))).blocks.filterIsInstance<FreeUpBlock.Progress>().single()
        assertEquals(FreeUpText.CHECK_RESUMING, resuming.line)
        assertNull(resuming.sub)
        assertEquals("6.1 GB of 41.2 GB", page(loaded(check = checking())).blocks.filterIsInstance<FreeUpBlock.Progress>().single().sub)
    }

    @Test
    fun aStoppedCheckOfADriveThatWentAwayOffersToGoOn() {
        val ui = loaded(check = FreeUpCheckState(lastEnd = CheckEnd.DESTINATION_GONE), summary = aSummary(noMatch = mapOf(FreeUpWhy.COPY_MISSING to 4)).copy(verified = 0))
        val p = page(ui.copy(choosing = true))
        val note = p.notes().first { it.text.startsWith("Stopped:") }
        assertEquals("Stopped: $DRIVE was disconnected. 4 copies were checked. Plug it back in to go on.", note.text)
        assertEquals(listOf(FreeUpAction.GO_ON), note.actions.map { it.action })
    }

    @Test
    fun aCheckThatStoppedForAnotherReasonSaysItWithoutGoOn() {
        for (end in listOf(CheckEnd.DESTINATION_CHANGED, CheckEnd.NO_ROOM, CheckEnd.VAULT_IMPORT_OPEN)) {
            val p = page(loaded(check = FreeUpCheckState(lastEnd = end)))
            val note = p.notes().firstOrNull { it.tone == NoteTone.WARNING }
            assertNotNull("$end", note)
            assertTrue("$end", note!!.actions.isEmpty())
        }
        // Location access taken back is put right here: the one button is the permission.
        val lost = page(loaded(check = FreeUpCheckState(lastEnd = CheckEnd.LOCATION_ACCESS_LOST))).notes().first { it.tone == NoteTone.WARNING }
        assertEquals(listOf(FreeUpAction.ALLOW_LOCATION), lost.actions.map { it.action })
    }

    @Test
    fun readingTheListFailingOffersTryAgain() {
        val p = page(loaded(offer = null))
        assertEquals(FreeUpStep.BLOCKED, p.step)
        assertEquals(FreeUpText.COULD_NOT_READ, p.notes().single().text)
        assertEquals(listOf(FreeUpAction.TRY_AGAIN), p.actions())
    }

    @Test
    fun whileTheScreenIsBusyTheCheckButtonIsOff() {
        val p = page(loaded().copy(busy = true))
        assertFalse(p.buttons()!!.primary!!.enabled)
        assertTrue(page(loaded()).buttons()!!.primary!!.enabled)
    }

    // ---- Why it cannot start (every refusal of design 2.4) ----

    @Test
    fun everyRefusalIsAPageWithItsWordsAndItsButton() {
        for (r in FreeUpRefusal.entries) {
            val p = page(loaded(refusal = r))
            assertEquals("$r", FreeUpStep.BLOCKED, p.step)
            val note = p.notes().first()
            assertEquals("$r", FreeUpText.refusal(r, DRIVE), note.text)
            // Two pass by themselves; three are what is not set up yet (nothing went wrong); the rest are something that stopped working.
            val passesByItself = r == FreeUpRefusal.BACKUP_RUNNING || r == FreeUpRefusal.VAULT_IMPORT_OPEN
            val notSetUp = r == FreeUpRefusal.NO_DESTINATION || r == FreeUpRefusal.CLOUD_DESTINATION || r == FreeUpRefusal.ON_THIS_PHONE
            assertEquals("$r", if (passesByItself) NoteTone.INFO else if (notSetUp) NoteTone.NEUTRAL else NoteTone.WARNING, note.tone)
            assertEquals("$r", listOfNotNull(FreeUpText.refusalAction(r)), note.actions.map { it.action })
            assertTrue("$r: no Check button on a page that cannot start", p.actions().none { it == FreeUpAction.CHECK })
        }
    }

    @Test
    fun aBackupRunningIsAPageWithNothingToTap() {
        val p = page(loaded(refusal = FreeUpRefusal.BACKUP_RUNNING))
        assertEquals("Waiting for the backup to finish. This page looks again by itself.", p.notes().single().text)
        assertEquals(emptyList<FreeUpAction>(), p.actions())
    }

    @Test
    fun aRefusalDoesNotHideWhatIsAlreadyInTrash() {
        val p = page(loaded(refusal = FreeUpRefusal.NOT_CONNECTED, summary = aSummary(inTrash = 3, inTrashBytes = 3_000_000_000L)))
        assertTrue(p.actions().contains(FreeUpAction.OPEN_TRASH))
        assertTrue(p.actions().contains(FreeUpAction.TRY_AGAIN))
    }

    // ---- Checking ----

    @Test
    fun checkingShowsHowFarAndOnlyStopAndCountsOnly() {
        val p = page(loaded(check = checking()))
        assertEquals(FreeUpStep.CHECKING, p.step)
        val progress = p.blocks.filterIsInstance<FreeUpBlock.Progress>().single()
        assertEquals("Checking 1,204 of 9,812 copies", progress.line)
        assertEquals("6.1 GB of 41.2 GB", progress.sub)
        assertEquals(6_100_000_000f / 41_200_000_000f, progress.fraction!!, 0.0001f)
        // Stop is outlined, not the accent: the one button of the page ends the work.
        assertNull(p.buttons()!!.primary)
        assertEquals(FreeUpAction.STOP_CHECK, p.buttons()!!.secondary.single().action)
        assertEquals("Stop", p.buttons()!!.secondary.single().label)
        assertTrue(p.texts().contains(FreeUpText.CHECKING_NOTE))
        assertTrue(p.blocks.none { it is FreeUpBlock.Choices })
    }

    @Test
    fun checkingByCountWhenTheBytesAreNotKnown() {
        val p = page(loaded(check = checking(done = 5, total = 10, bytesDone = 0, bytesTotal = 0)))
        assertEquals(0.5f, p.blocks.filterIsInstance<FreeUpBlock.Progress>().single().fraction!!, 0f)
        assertNull(p.blocks.filterIsInstance<FreeUpBlock.Progress>().single().sub)
    }

    @Test
    fun aCheckWaitingToStartSaysItGoesAfterABackup() {
        val queued = page(loaded(check = FreeUpCheckState(queued = true)))
        assertEquals(FreeUpText.CHECK_QUEUED, queued.blocks.filterIsInstance<FreeUpBlock.Progress>().single().line)
        assertNull(queued.blocks.filterIsInstance<FreeUpBlock.Progress>().single().fraction)
        val starting = page(loaded().copy(starting = true))
        assertEquals("Getting ready", starting.blocks.filterIsInstance<FreeUpBlock.Progress>().single().line)
    }

    // ---- Ready ----

    private val readySummary = aSummary(verified = 9_790, verifiedBytes = 41_000_000_000L)

    @Test
    fun readySaysHowManyMatchWhatHappensNextAndWaitsForTheTap() {
        val p = page(loaded(summary = readySummary))
        assertEquals(FreeUpStep.READY, p.step)
        val headline = p.blocks.filterIsInstance<FreeUpBlock.Headline>().single()
        assertEquals("9,790 copies match.", headline.big)
        assertEquals("41.0 GB can leave this phone.", headline.sub)
        assertTrue(p.texts().contains("Move sends up to 9,790 photos and videos on this phone to Trash. They stay there 30 days and you can put them back. When Trash is emptied, $DRIVE holds the only copy. Keep it safe."))
        assertTrue("nothing has moved yet: no word of emptying Trash", p.everyText().none { it.contains("Empty Trash") || it.contains("delete them in Trash") })
        assertEquals("Move 9,790 items to Trash", p.buttons()!!.primary!!.label)
        assertEquals(listOf(FreeUpAction.CHOOSE_AGAIN), p.buttons()!!.secondary.map { it.action })
        assertNull("no dialog until the button is tapped", p.confirm)
    }

    @Test
    fun readyWithCopiesThatDoNotMatchOffersBackUpAgainAndShowThem() {
        val s = aSummary(verified = 9_790, verifiedBytes = 41_000_000_000L, noMatch = mapOf(FreeUpWhy.COPY_MISSING to 12, FreeUpWhy.COPY_DIFFERENT to 10, FreeUpWhy.PHOTO_CHANGED to 1), backUpAgain = 22)
        val note = page(loaded(summary = s)).notes().first { it.tone == NoteTone.WARNING }
        assertEquals("23 copies do not match. Those photos stay on this phone.", note.text)
        assertEquals(listOf(FreeUpAction.BACK_UP_AGAIN, FreeUpAction.SHOW_THEM), note.actions.map { it.action })
    }

    @Test
    fun backUpAgainIsOfferedOnlyForCopiesItCanFix() {
        val s = aSummary(verified = 5, verifiedBytes = 5_000, noMatch = mapOf(FreeUpWhy.PHOTO_CHANGED to 2), backUpAgain = 0)
        val note = page(loaded(summary = s)).notes().first { it.tone == NoteTone.WARNING }
        assertEquals(listOf(FreeUpAction.SHOW_THEM), note.actions.map { it.action })
    }

    @Test
    fun readyWhenNothingMatchedHasNoMoveButton() {
        val p = page(loaded(summary = aSummary(noMatch = mapOf(FreeUpWhy.COPY_MISSING to 3), backUpAgain = 3)))
        assertEquals(FreeUpStep.READY, p.step)
        assertTrue(p.texts().contains("No copy on $DRIVE matched its photo, so nothing can be moved."))
        assertTrue(p.actions().none { it == FreeUpAction.MOVE })
        assertEquals(FreeUpAction.CHOOSE_AGAIN, p.buttons()!!.primary!!.action)
    }

    @Test
    fun theMediaManagementLineAndItsButton() {
        val denied = page(loaded(summary = readySummary, manage = ManageStatus.NOT_ALLOWED))
        val note = denied.notes().first { it.text.startsWith("Android asks") }
        assertEquals("Android asks you to allow this once for every 200 items, about 49 times in all. Allow media management to skip that.", note.text)
        assertEquals(listOf(FreeUpAction.ALLOW_MEDIA_MANAGEMENT), note.actions.map { it.action })
        val old = page(loaded(summary = readySummary, manage = ManageStatus.UNSUPPORTED))
        assertEquals("Android asks you to allow this once for every 200 items, about 49 times in all.", old.notes().first { it.text.startsWith("Android asks") }.text)
        assertTrue(old.actions().none { it == FreeUpAction.ALLOW_MEDIA_MANAGEMENT })
        val allowed = page(loaded(summary = readySummary, manage = ManageStatus.ALLOWED))
        assertTrue(allowed.notes().any { it.text.startsWith("Media management is allowed") })
        assertTrue(allowed.actions().none { it == FreeUpAction.ALLOW_MEDIA_MANAGEMENT })
    }

    @Test
    fun theCheckIsValidUntilAndSaysSo() {
        val p = page(loaded(summary = readySummary))
        assertTrue(p.texts().any { it.startsWith("Checked until 15 Jan, ") && it.endsWith("After that, check them again before moving.") })
    }

    @Test
    fun theConfirmSaysTheCountTheOnlyCopyAndHasTwoPlainButtons() {
        val p = page(loaded(summary = readySummary).copy(confirming = true))
        val c = p.confirm!!
        assertEquals("Move 9,790 items to Trash?", c.title)
        assertEquals(FreeUpText.moveBody(DRIVE), c.text)
        assertEquals(FreeUpAction.CONFIRM_MOVE, c.confirm.action)
        assertEquals("Move to Trash", c.confirm.label)
        assertEquals(FreeUpAction.CANCEL_MOVE, c.cancel.action)
        assertEquals("Cancel", c.cancel.label)
        // A confirm with nothing left to move is not shown.
        assertNull(page(loaded().copy(confirming = true)).confirm)
    }

    // ---- Moving ----

    @Test
    fun movingShowsHowFarAndStop() {
        val p = page(loaded(summary = readySummary).copy(move = MoveRun(2_000, 9_790)))
        assertEquals(FreeUpStep.MOVING, p.step)
        val progress = p.blocks.filterIsInstance<FreeUpBlock.Progress>().single()
        assertEquals("Moving 2,000 of 9,790 to Trash", progress.line)
        assertEquals(2_000f / 9_790f, progress.fraction!!, 0.0001f)
        assertNull(progress.sub)
        assertNull(p.buttons()!!.primary)
        assertEquals(FreeUpAction.STOP_MOVE, p.buttons()!!.secondary.single().action)
        assertTrue(p.buttons()!!.secondary.single().enabled)
        assertTrue(p.texts().contains(FreeUpText.MOVING_NOTE))
        assertTrue("the user is told to leave the photos alone while they move", FreeUpText.MOVING_NOTE.contains("Leave these photos as they are until this is done."))
        // And that leaving the screen or the app, or turning the screen off, stops the move: what FreeUpScreen does (Back, the arrow,
        // ON_STOP, dispose); it keeps the screen on while moving, so the timeout is not one of them. That line is in view while photos
        // move (never behind the "How it works" row); the longer note is behind it.
        val stay = p.blocks.filterIsInstance<FreeUpBlock.Text>().single { it.text == FreeUpText.MOVING_STAY }
        assertFalse("staying is in view", stay.detail || stay.quiet)
        assertEquals("Stay on this screen. Leaving it or turning the screen off stops the move.", FreeUpText.MOVING_STAY)
        assertTrue(p.blocks.filterIsInstance<FreeUpBlock.Text>().single { it.text == FreeUpText.MOVING_NOTE }.detail)
        assertNull(p.confirm)
    }

    @Test
    fun stoppingIsSaidAndStopIsOff() {
        val p = page(loaded().copy(move = MoveRun(2_000, 9_790, stopping = true)))
        assertEquals(FreeUpText.STOPPING, p.blocks.filterIsInstance<FreeUpBlock.Progress>().single().sub)
        assertFalse(p.buttons()!!.secondary.single().enabled)
    }

    // ---- Result ----

    private val moved = MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 41_000_000_000L, trashEndsSec = 1_800_000_000L, batch = "m1")
    private val inTrashSummary = aSummary(inTrash = 9_790, inTrashBytes = 41_000_000_000L, trashEndsSec = 1_800_000_000L)

    @Test
    fun theResultSaysWhatMovedWhereItIsAndWhenAndroidEmptiesIt() {
        val p = page(loaded(summary = inTrashSummary).copy(result = moved))
        assertEquals(FreeUpStep.RESULT, p.step)
        val headline = p.blocks.filterIsInstance<FreeUpBlock.Headline>().single()
        assertEquals("Moved 9,790 items to Trash.", headline.big)
        assertEquals("41.0 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", headline.sub)
        assertTrue(p.texts().contains("To get the space now, delete them in Trash. Emptying Trash also deletes anything else in it."))
        // The accent is Done: it does not lead to the one step that cannot be undone. Open Trash and Put them back are outlined.
        assertEquals(FreeUpAction.DONE, p.buttons()!!.primary!!.action)
        // Put them back comes before Open Trash, and Done (filled) is the last one drawn: the button that lets go of the undo is not the first in reach.
        assertEquals(listOf(FreeUpAction.PUT_BACK, FreeUpAction.OPEN_TRASH), p.buttons()!!.secondary.map { it.action })
        assertTrue(p.buttons()!!.primaryLast)
    }

    @Test
    fun thereIsNoEmptyNowButtonOnTheResult() {
        val p = page(loaded(summary = inTrashSummary).copy(result = moved))
        assertTrue(p.everyText().none { it.contains("Empty them") })
        // No button deletes or empties: the way on is Open Trash. The words may say what deleting there does, once, and that Trash holds more.
        assertTrue(p.actions().none { FreeUpText.actionLabel(it, 1, US).let { l -> l.contains("Empty") || l.contains("Delete") } })
        assertEquals(listOf(FreeUpText.emptyTrashNow()), p.everyText().filter { Regex("""(?i)\bdelete\b""").containsMatchIn(it) })
    }

    @Test
    fun photosMaybeMovedAfterTheyChangedAreSaidOnceWithTheWayToTrashAndNoWordOfDeleting() {
        // Ten days before Android deletes the first of them (found long after their trash, so never "30 days").
        val ends = 1_700_000_000L + 10 * 24 * 3600
        val line = FreeUpTrashText.changedThenTrashed(2, ends, 1_700_000_000_000L, US, UTC)
        assertEquals("2 photos may have been moved to Trash by Free up space or another app after they changed. Check Trash: Android deletes them by itself from 24 Nov.", line)
        fun trashButtons(p: FreeUpPage) = p.actions().count { it == FreeUpAction.OPEN_TRASH }
        // Nothing else in Trash: its own note leads there.
        val alone = page(loaded(summary = aSummary().copy(changedThenTrashed = 2, changedThenTrashedEndsSec = ends)))
        val note = alone.notes().single { it.text == line }
        assertEquals(NoteTone.WARNING, note.tone)
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), note.actions.map { it.action })
        // Photos of a move in Trash too: the Trash note keeps the one button, and says nothing of deleting there.
        val both = page(loaded(summary = inTrashSummary.copy(changedThenTrashed = 2, changedThenTrashedEndsSec = ends)))
        assertEquals(1, both.notes().count { it.text == line })
        assertEquals(1, trashButtons(both))
        assertTrue(both.everyText().none { Regex("""(?i)\bdelete\b""").containsMatchIn(it) })
        // The result: said once, from the journal read after the move, or before it with this move's own; no invitation to empty Trash.
        val read = page(loaded(summary = inTrashSummary.copy(changedThenTrashed = 2, changedThenTrashedEndsSec = ends)).copy(result = moved.copy(changedThenTrashed = 1), resultInTrash = 9_790))
        assertEquals(1, read.notes().count { it.text == line })
        assertFalse(read.texts().contains(FreeUpText.emptyTrashNow()))
        val unread = page(loaded(summary = inTrashSummary.copy(changedThenTrashed = 1, changedThenTrashedEndsSec = ends)).copy(result = moved.copy(changedThenTrashed = 1)))
        assertEquals(1, unread.notes().count { it.text == line })
        assertFalse(read.everyText().any { it.startsWith("Left alone") })
    }

    @Test
    fun noWordOfDeletingInTrashAfterAPutBackOrBesideChangedPhotos() {
        val after = page(loaded(summary = inTrashSummary).copy(result = moved, putBack = PutBackNote("Put back 200 items.", "m1", 9_590, 0, inTrashAt = 9_790)))
        assertFalse("the owner just undid it: the way to delete is no news", after.texts().contains(FreeUpText.emptyTrashNow()))
        val changed = page(loaded(summary = inTrashSummary).copy(result = moved.copy(changed = 3)))
        assertFalse("changed photos ask for Restore, not for emptying", changed.texts().contains(FreeUpText.emptyTrashNow()))
        assertTrue("a clean result says it", page(loaded(summary = inTrashSummary).copy(result = moved)).texts().contains(FreeUpText.emptyTrashNow()))
    }

    @Test
    fun theAccentIsDoneOnACleanResultAndOpenTrashOnlyWhereThePageSendsTheOwnerThere() {
        fun primary(ui: FreeUpUi) = page(ui).buttons()!!.primary?.action
        val s = inTrashSummary
        assertEquals("a clean move", FreeUpAction.DONE, primary(loaded(summary = s).copy(result = moved)))
        // The page cannot tell whether changed photos are in Trash or still on the phone, so it does not make Open Trash the accent.
        assertEquals("changed photos: not known to be in Trash", FreeUpAction.DONE, primary(loaded(summary = s).copy(result = moved.copy(changed = 2))))
        assertEquals(listOf(FreeUpAction.PUT_BACK, FreeUpAction.OPEN_TRASH), page(loaded(summary = s).copy(result = moved.copy(changed = 2))).buttons()!!.secondary.map { it.action })
        assertEquals("an error: look in Trash", FreeUpAction.OPEN_TRASH, primary(loaded(summary = s).copy(result = MoveResult(MoveEnd.NO_ANSWER), moveFailed = true)))
        val late = MoveResult(MoveEnd.NO_ANSWER, waiting = 200, batch = "m1")
        assertEquals("photos that settled late", FreeUpAction.OPEN_TRASH, primary(loaded(summary = aSummary(inTrash = 200)).copy(result = late, resultInTrash = 0)))
        assertNull("nothing in Trash, nothing to open", primary(loaded(summary = aSummary()).copy(result = MoveResult(MoveEnd.DECLINED, notMoved = 5))))
        // Done is never twice: it is the primary or it is the last of the others; as the primary it is drawn last, and only then.
        for (ui in listOf(loaded(summary = s).copy(result = moved), loaded(summary = s).copy(result = moved.copy(changed = 2)))) {
            assertEquals(1, page(ui).actions().count { it == FreeUpAction.DONE })
            assertTrue(page(ui).buttons()!!.primaryLast)
        }
        val error = page(loaded(summary = s).copy(result = MoveResult(MoveEnd.NO_ANSWER), moveFailed = true)).buttons()!!
        assertFalse("Open Trash leads, so it is drawn first", error.primaryLast)
    }

    @Test
    fun putThemBackIsOnlyOfferedWhileTheyAreInTrashAndTheMoveIsKnown() {
        assertTrue(page(loaded(summary = inTrashSummary).copy(result = moved)).actions().contains(FreeUpAction.PUT_BACK))
        assertFalse(page(loaded(summary = aSummary()).copy(result = moved)).actions().contains(FreeUpAction.PUT_BACK))
        assertFalse(page(loaded(summary = inTrashSummary).copy(result = moved.copy(batch = ""))).actions().contains(FreeUpAction.PUT_BACK))
    }

    @Test
    fun aDeclinedDialogSaysNothingMovedAndWhatStaysUntilWhen() {
        val declined = MoveResult(MoveEnd.DECLINED, notMoved = 200)
        val p = page(loaded(summary = aSummary(verified = 200, verifiedBytes = 200_000)).copy(result = declined))
        assertEquals("Nothing was moved.", p.blocks.filterIsInstance<FreeUpBlock.Headline>().single().big)
        val note = p.notes().single()
        assertEquals("200 items stay on this phone, checked until 15 Jan, 8:00 AM.", note.text)
        assertEquals(listOf(FreeUpAction.MOVE), note.actions.map { it.action })
        assertEquals("Move 200 items to Trash", note.actions.single().label)
        assertEquals("a no is the user's own answer, not a warning", NoteTone.NEUTRAL, note.tone)
        assertTrue(p.buttons()!!.primary == null)
    }

    @Test
    fun stoppedHalfWaySaysHowManyMovedAndOffersGoOn() {
        val stopped = MoveResult(MoveEnd.STOPPED, moved = 4_000, movedBytes = 20_000_000_000L, trashEndsSec = 1_800_000_000L, notMoved = 5_790, batch = "m1")
        val p = page(loaded(summary = aSummary(verified = 5_790, verifiedBytes = 20_000_000_000L, inTrash = 4_000, inTrashBytes = 20_000_000_000L)).copy(result = stopped))
        val note = p.notes().single()
        assertEquals("Stopped: 4,000 moved to Trash. 5,790 items stay on this phone, checked until 15 Jan, 8:00 AM, not moved yet.", note.text)
        assertEquals(listOf(FreeUpAction.GO_ON), note.actions.map { it.action })
        assertEquals(NoteTone.NEUTRAL, note.tone)
        assertEquals(FreeUpAction.DONE, p.buttons()!!.primary!!.action)
        assertEquals(listOf(FreeUpAction.PUT_BACK, FreeUpAction.OPEN_TRASH), p.buttons()!!.secondary.map { it.action })
    }

    @Test
    fun theButtonThatOpensTheConfirmLooksOffWhileTheDriveIsRefusedBecauseTheConfirmCannotComeUp() {
        for ((end, action) in listOf(MoveEnd.STOPPED to FreeUpAction.GO_ON, MoveEnd.DECLINED to FreeUpAction.MOVE, MoveEnd.COULD_NOT_ASK to FreeUpAction.TRY_AGAIN)) {
            val r = MoveResult(end, moved = 4_000, movedBytes = 1, notMoved = 5_790, batch = "m1")
            val ui = loaded(summary = aSummary(verified = 5_790, verifiedBytes = 1, inTrash = 4_000, inTrashBytes = 1)).copy(result = r)
            assertTrue("$end", page(ui).notes().single().actions.single { it.action == action }.enabled)
            val shown = page(ui.copy(refusal = FreeUpRefusal.BACKUP_RUNNING))
            assertFalse("$end: a backup is running, the confirm would not come up", shown.notes().first().actions.single { it.action == action }.enabled)
            // The button says nothing of why, so the page does, right under the ending: the line the Blocked page says for it.
            assertEquals("$end", FreeUpText.refusal(FreeUpRefusal.BACKUP_RUNNING, DRIVE), shown.notes()[1].text)
            assertEquals(NoteTone.INFO, shown.notes()[1].tone)
            assertTrue(shown.notes()[1].actions.isEmpty())
            assertEquals("no reason while nothing is refused", 1, page(ui).notes().size)
            // Put them back and Done are not the confirm: they stay as they were.
            assertTrue(shown.buttons()!!.secondary.all { it.enabled })
            // A list that could not be read is as much a refusal: the confirm closes at once, so the button looks off and the page says so.
            val unread = page(ui.copy(couldNotRead = true))
            assertFalse("$end: the confirm would close at once", unread.notes().first().actions.single { it.action == action }.enabled)
            assertEquals(FreeUpText.COULD_NOT_READ_LIST, unread.notes()[1].text)
            assertEquals(NoteTone.WARNING, unread.notes()[1].tone)
        }
        // The permission button is not about the drive.
        val lost = MoveResult(MoveEnd.LOCATION_ACCESS_LOST, moved = 1, movedBytes = 1, batch = "m1")
        val ui = loaded(summary = aSummary(verified = 5, verifiedBytes = 1, inTrash = 1, inTrashBytes = 1)).copy(result = lost, refusal = FreeUpRefusal.BACKUP_RUNNING)
        assertTrue(page(ui).notes().first { it.actions.isNotEmpty() }.actions.single().enabled)
        // And its button is not off, so there is nothing to explain: no reason note beside the ending of a lost permission.
        assertTrue(page(ui).notes().none { it.text == FreeUpText.refusal(FreeUpRefusal.BACKUP_RUNNING, DRIVE) })
        // Nor under an ending with no button to tap again (nothing checked is waiting).
        val none = loaded(summary = aSummary(verified = 0, inTrash = 4_000, inTrashBytes = 1)).copy(result = MoveResult(MoveEnd.STOPPED, moved = 4_000, movedBytes = 1, batch = "m1"), refusal = FreeUpRefusal.BACKUP_RUNNING)
        assertTrue(page(none).notes().none { it.text == FreeUpText.refusal(FreeUpRefusal.BACKUP_RUNNING, DRIVE) })
    }

    @Test
    fun noAnswerSeenSaysToOpenFreeUpSpaceAgainAndOffersNothingToTap() {
        val p = page(loaded(summary = aSummary(moving = 200)).copy(result = MoveResult(MoveEnd.NO_ANSWER, notMoved = 0, waiting = 200)))
        val note = p.notes().single()
        assertEquals(FreeUpText.NO_ANSWER, note.text)
        assertEquals(NoteTone.INFO, note.tone)
        assertTrue(note.actions.isEmpty())
        assertEquals(listOf(FreeUpAction.DONE), p.buttons()!!.secondary.map { it.action })
    }

    @Test
    fun noAnswerAndWaitingAreSaidOnlyWhileTheJournalStillHoldsPhotosForAndroid() {
        val r = MoveResult(MoveEnd.NO_ANSWER, moved = 200, movedBytes = 2_000, waiting = 200, batch = "m1")
        val waiting = page(loaded(summary = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 200)).copy(result = r))
        assertEquals(listOf(FreeUpText.NO_ANSWER), waiting.notes().map { it.text })
        assertTrue(waiting.texts().any { it.contains("200 are waiting for Android") })
        // Before any read after the move (the summary is the one from before it) nothing is known of what waits: the lines are said.
        val unread = page(loaded(summary = aSummary(moving = 0)).copy(result = r, resultInTrash = -1))
        assertEquals(listOf(FreeUpText.NO_ANSWER), unread.notes().map { it.text })
        assertTrue(unread.texts().any { it.contains("200 are waiting for Android") })
        // An Allow landed and a read after the move shows it: all 400 are in Trash and nothing waits, so neither line is true.
        val landed = page(loaded(summary = aSummary(inTrash = 400, inTrashBytes = 4_000, moving = 0)).copy(result = r, resultInTrash = 400))
        assertEquals("Moved 200 items to Trash.", landed.headline().big)
        assertTrue(landed.notes().none { it.text == FreeUpText.NO_ANSWER })
        assertTrue(landed.texts().none { it.contains("are waiting for Android") })
        assertTrue("what the headline cannot count is said", FreeUpText.waitingSettled() in landed.texts())
        assertNull("no figure: the move's bytes and date are the first batches', and the Trash holds the late ones too", landed.headline().sub)
        assertTrue(FreeUpAction.PUT_BACK in landed.actions())
        assertTrue(FreeUpAction.OPEN_TRASH in landed.actions())
        // The count in Trash is the one the result first saw (a put back of one batch, and the other left): still not the move's figure.
        val same = page(loaded(summary = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 0)).copy(result = r, resultInTrash = 200, putBack = PutBackNote("x", "m1", 200, 0, inTrashAt = 200, back = 200)))
        assertNull(same.headline().sub)
        // A move whose photos never waited says nothing of it.
        val done = page(loaded(summary = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 0)).copy(result = MoveResult(MoveEnd.DONE, moved = 200, movedBytes = 2_000, batch = "m1"), resultInTrash = 200))
        assertTrue(FreeUpText.waitingSettled() !in done.texts())
        assertNotNull(done.headline().sub)
    }

    @Test
    fun aMoveThatGotNoAnswerAndMovedNothingOffersPutThemBackAndSaysWhereToLookOnceItsPhotosSettled() {
        val r = MoveResult(MoveEnd.NO_ANSWER, waiting = 200, batch = "m1")
        val waiting = page(loaded(summary = aSummary(moving = 200)).copy(result = r, resultInTrash = 0))
        assertEquals(FreeUpText.WAITING_FOR_ANDROID, waiting.headline().big)
        assertTrue(FreeUpAction.PUT_BACK in waiting.actions())
        // The late Allow landed: 200 in Trash, none waiting. The words of the move are not what is true now.
        val landed = page(loaded(summary = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 0)).copy(result = r, resultInTrash = 0))
        assertEquals(FreeUpText.MAY_BE_IN_TRASH, landed.headline().big)
        assertEquals(FreeUpAction.OPEN_TRASH, landed.buttons()!!.primary!!.action)
        assertTrue(FreeUpAction.PUT_BACK in landed.actions())
        assertTrue(landed.notes().none { it.text == FreeUpText.NO_ANSWER })
        assertTrue("the headline says it already", FreeUpText.waitingSettled() !in landed.texts())
        // What the headline offers is true: Put them back is under it, and the line says what it puts back. A move with no batch offers neither.
        assertEquals(FreeUpText.putBackFindsThem(), landed.headline().sub)
        val noBatch = page(loaded(summary = aSummary(inTrash = 200, moving = 0)).copy(result = MoveResult(MoveEnd.NO_ANSWER, waiting = 200), resultInTrash = 0))
        assertEquals(FreeUpText.MAY_BE_IN_TRASH, noBatch.headline().big)
        assertNull(noBatch.headline().sub)
        // The line under "Moved N" says where the late ones are only while Put them back, which it names, is there.
        val moved = MoveResult(MoveEnd.NO_ANSWER, moved = 200, movedBytes = 2_000, waiting = 200, batch = "m1")
        val inTrash = aSummary(inTrash = 400, inTrashBytes = 4_000, moving = 0)
        assertTrue(FreeUpText.waitingSettled() in page(loaded(summary = inTrash).copy(result = moved, resultInTrash = 0)).texts())
        assertFalse(FreeUpText.waitingSettled() in page(loaded(summary = inTrash).copy(result = moved.copy(batch = ""), resultInTrash = 0)).texts())
        // Before any read after the move nothing is known: still waiting. And a move with no batch has nothing to put back.
        assertEquals(FreeUpText.WAITING_FOR_ANDROID, page(loaded(summary = aSummary(inTrash = 200, moving = 0)).copy(result = r, resultInTrash = -1)).headline().big)
        assertFalse(FreeUpAction.PUT_BACK in page(loaded(summary = aSummary(inTrash = 200, moving = 0)).copy(result = MoveResult(MoveEnd.NO_ANSWER, waiting = 200), resultInTrash = 0)).actions())
        // Nothing in Trash and nothing settling: there is nothing to put back.
        assertFalse(FreeUpAction.PUT_BACK in page(loaded(summary = aSummary()).copy(result = r, resultInTrash = 0)).actions())
    }

    @Test
    fun putThemBackIsOfferedForAMoveThatWaitedForAnAnswerOrLeftPhotosWaitingWhateverItMoved() {
        // No answer and no photos counted as waiting, with photos settling in the journal; and a move that stopped with some waiting.
        val noAnswer = page(loaded(summary = aSummary(moving = 3)).copy(result = MoveResult(MoveEnd.NO_ANSWER, batch = "m1"), resultInTrash = 0))
        assertTrue(FreeUpAction.PUT_BACK in noAnswer.actions())
        val stopped = page(loaded(summary = aSummary(inTrash = 5)).copy(result = MoveResult(MoveEnd.STOPPED, waiting = 5, batch = "m1"), resultInTrash = 0))
        assertTrue(FreeUpAction.PUT_BACK in stopped.actions())
    }

    @Test
    fun putThemBackLooksDeadOnlyWhileTheNoteOfTheLastTapSaysThereIsNothingForAnotherTapToDo() {
        val r = MoveResult(MoveEnd.NO_ROOM, moved = 400, movedBytes = 4_000, batch = "m1")
        val s = aSummary(inTrash = 0, moving = 200)
        fun button(note: PutBackNote?) = page(loaded(summary = s).copy(result = r, putBack = note)).buttons()!!.secondary.single { it.action == FreeUpAction.PUT_BACK }
        assertTrue(button(null).enabled)
        assertTrue(button(PutBackNote("x", "m1", 0, 0, back = 200, movingAt = 200)).enabled)
        assertFalse(button(PutBackNote("x", "m1", 0, 0, back = 0, movingAt = 200, waits = true)).enabled)
        // A note of another batch says nothing of this result's button.
        assertTrue(button(PutBackNote("x", "m0", 0, 0, back = 0, movingAt = 200, waits = true)).enabled)
    }

    @Test
    fun couldNotAskAndroidOffersTryAgain() {
        val p = page(loaded(summary = aSummary(verified = 200, verifiedBytes = 1)).copy(result = MoveResult(MoveEnd.COULD_NOT_ASK, notMoved = 200)))
        val note = p.notes().single()
        assertEquals("Android's confirmation could not be shown. Try again.", note.text)
        assertEquals(listOf(FreeUpAction.TRY_AGAIN), note.actions.map { it.action })
    }

    @Test
    fun whatChangedBetweenTheCheckAndTheMoveIsCountedAndNeverMoved() {
        val r = MoveResult(MoveEnd.DONE, moved = 100, movedBytes = 1, changed = 18, alreadyInTrash = 3, putBack = 1, batch = "m1")
        val p = page(loaded(summary = inTrashSummary).copy(result = r))
        val texts = p.texts()
        // Straight under the headline, as a warning, and with no invitation to empty Trash while it stands.
        val note = p.blocks[1] as FreeUpBlock.Note
        assertEquals(FreeUpText.changedAfterCheck(18, US), note.text)
        assertEquals(NoteTone.WARNING, note.tone)
        assertFalse(texts.contains(FreeUpText.emptyTrashNow()))
        assertEquals("Put them back does not cover a changed photo, so the warning does not send anyone to it", -1, note.text.indexOf("Put them back"))
        assertTrue(texts.contains("Left alone: 3 were already in Trash or are no longer on this phone."))
        assertTrue(texts.contains("1 changed while it was moved and was put back."))
    }

    @Test
    fun noRetryWhenNothingCheckedIsLeft() {
        for (end in listOf(MoveEnd.DECLINED, MoveEnd.STOPPED, MoveEnd.COULD_NOT_ASK, MoveEnd.DESTINATION_GONE)) {
            val p = page(loaded(summary = aSummary()).copy(result = MoveResult(end, notMoved = 5)))
            assertTrue("$end", p.notes().single().actions.isEmpty())
        }
    }

    @Test
    fun everyEndOfAMoveIsAPageWithWordsAndADoneButton() {
        for (end in MoveEnd.entries) {
            val p = page(loaded(summary = aSummary(verified = 5, verifiedBytes = 5)).copy(result = MoveResult(end, moved = 0, notMoved = 5)))
            assertEquals("$end", FreeUpStep.RESULT, p.step)
            assertTrue("$end", p.actions().contains(FreeUpAction.DONE))
            assertTrue("$end", p.everyText().all { it.isNotBlank() })
        }
    }

    // ---- The words, over every page ----

    @Test
    fun noPageSaysAnythingAboutPeopleOrTheUsSpellingOfFavouriteOrUsesADash() {
        val uis = buildList {
            add(loaded())
            add(loaded(check = checking()))
            add(loaded(summary = readySummary).copy(confirming = true))
            add(loaded().copy(move = MoveRun(1, 5)))
            add(loaded(summary = inTrashSummary).copy(result = moved))
            FreeUpRefusal.entries.forEach { add(loaded(refusal = it)) }
            MoveEnd.entries.forEach { add(loaded().copy(result = MoveResult(it, notMoved = 3))) }
        }
        val bad = Regex("""(?i)\b(face|faces|person|people|recogni\w*)\b|avorite|—|–""")
        for (ui in uis) for (t in page(ui).everyText()) assertFalse(t, bad.containsMatchIn(t))
    }

    @Test
    fun whileTheScreenIsBusyTheMoveButtonIsOff() {
        val ready = loaded(summary = aSummary(verified = 9_790, verifiedBytes = 41_000_000_000L))
        val move = { ui: FreeUpUi -> page(ui).blocks.filterIsInstance<FreeUpBlock.Buttons>().single().primary!! }
        assertTrue(move(ready).enabled)
        assertFalse(move(ready.copy(busy = true)).enabled)
    }

    @Test
    fun aResultThatMovedNothingOffersNoPutBackEvenWithOldPhotosInTrash() {
        val ui = loaded(summary = aSummary(verified = 9_790, verifiedBytes = 1, inTrash = 120, inTrashBytes = 1)).copy(result = MoveResult(MoveEnd.DECLINED, notMoved = 9_790, batch = "m1"))
        assertFalse(FreeUpAction.PUT_BACK in page(ui).actions())
        val moved = ui.copy(result = MoveResult(MoveEnd.DONE, moved = 9_790, movedBytes = 1, batch = "m1"))
        assertTrue(FreeUpAction.PUT_BACK in page(moved).actions())
    }

    @Test
    fun theChoosePageAlwaysSaysWhatNeverMoves() {
        val p = page(loaded())
        assertTrue(p.texts().contains(FreeUpText.ALWAYS_KEPT))
        for (word in listOf("albums", "tags", "memory cover", "date you set", "stay on this phone")) assertTrue(word, FreeUpText.ALWAYS_KEPT.contains(word))
    }

    @Test
    fun whatWentWrongInAMoveIsAWarning() {
        for (end in listOf(MoveEnd.COULD_NOT_ASK, MoveEnd.DESTINATION_GONE, MoveEnd.DESTINATION_CHANGED, MoveEnd.LOCATION_ACCESS_LOST, MoveEnd.NO_ROOM, MoveEnd.BUSY, MoveEnd.NOTHING_TO_MOVE)) {
            val p = page(loaded(summary = aSummary(verified = 5, verifiedBytes = 5_000)).copy(result = MoveResult(end, notMoved = 5)))
            assertEquals("$end", NoteTone.WARNING, p.notes().single().tone)
        }
    }

    @Test
    fun aMoveThatThrewSaysItStoppedAndWhereToLookWithNoCountAndNoFigure() {
        // Whatever the result or the journal holds, no number is said: a difference of two reads is not this move's.
        val withCounts = MoveResult(MoveEnd.NO_ANSWER, moved = 120, movedBytes = 120_000, waiting = 30, alreadyInTrash = 3)
        for (r in listOf(withCounts, MoveResult(MoveEnd.NO_ANSWER))) {
            val p = page(loaded(summary = aSummary(inTrash = 120, inTrashBytes = 120_000)).copy(result = r, moveFailed = true))
            assertEquals(FreeUpStep.RESULT, p.step)
            assertEquals("The move stopped.", p.headline().big)
            assertNull("no figure for how much will be free", p.headline().sub)
            assertEquals(listOf("An error stopped the move. Some photos may be in Trash now, but this page cannot tell which. Open Trash to look."), p.notes().map { it.text })
            assertEquals(NoteTone.WARNING, p.notes().single().tone)
            assertEquals(FreeUpAction.OPEN_TRASH, p.buttons()!!.primary!!.action)
            assertEquals(listOf(FreeUpAction.DONE), p.buttons()!!.secondary.map { it.action })
            assertFalse("a move that threw has no batch to put back", FreeUpAction.PUT_BACK in p.actions())
            assertTrue(p.blocks.filterIsInstance<FreeUpBlock.Text>().none { it.text.any(Char::isDigit) })
            assertFalse("the page sends to Trash by its button and says nothing of deleting there", FreeUpText.emptyTrashNow() in p.texts())
        }
        // A note of an earlier put back that lost some does not carry a second way to Trash: the button is there.
        val withNote = page(loaded(summary = aSummary(inTrash = 120, inTrashBytes = 120_000)).copy(result = MoveResult(MoveEnd.NO_ANSWER), moveFailed = true, putBack = PutBackNote("words $goneWords", "", 0, 3)))
        assertEquals(1, withNote.actions().count { it == FreeUpAction.OPEN_TRASH })
        assertTrue(withNote.notes().single { it.text.contains("could not be put back") }.actions.isEmpty())
        // "Waiting for Android" only while the journal shows photos waiting now, whatever the result says it saw at the throw.
        // ... and only once a read AFTER the move has succeeded (resultInTrash is set by it): the summary a page holds when both reads
        // after a throw failed is the one from before the move, and photos waiting in it are not this move's to say are waiting now.
        val beforeTheMove = page(loaded(summary = aSummary(moving = 30)).copy(result = MoveResult(MoveEnd.NO_ANSWER), moveFailed = true, resultInTrash = -1))
        assertEquals(FreeUpText.MOVE_STOPPED, beforeTheMove.headline().big)
        assertEquals(listOf(FreeUpText.MOVE_STOPPED_NOTE), beforeTheMove.notes().map { it.text })
        val waiting = page(loaded(summary = aSummary(moving = 30)).copy(result = MoveResult(MoveEnd.NO_ANSWER), moveFailed = true, resultInTrash = 0))
        assertEquals(FreeUpText.WAITING_FOR_ANDROID, waiting.headline().big)
        assertEquals(listOf(FreeUpText.MOVE_STOPPED_NOTE), waiting.notes().map { it.text })
        val settled = page(loaded(summary = aSummary(inTrash = 30, inTrashBytes = 1)).copy(result = MoveResult(MoveEnd.NO_ANSWER, waiting = 30), moveFailed = true))
        assertEquals("a result that once saw 30 waiting no longer says so", FreeUpText.MOVE_STOPPED, settled.headline().big)
        // The same result without the flag is the answer Android has not given, said as before.
        val more = MoveResult(MoveEnd.NO_ANSWER, moved = 120, movedBytes = 120_000)
        assertEquals("Moved 120 items to Trash.", page(loaded(summary = aSummary(inTrash = 120, inTrashBytes = 1)).copy(result = more)).headline().big)
    }

    @Test
    fun putThemBackIsOfferedWhilePhotosOfTheMoveAreStillBeingSettledAndNotWhenNothingIsLeft() {
        val r = MoveResult(MoveEnd.NO_ROOM, moved = 400, movedBytes = 4_000, batch = "m1")
        assertTrue(FreeUpAction.PUT_BACK in page(loaded(summary = aSummary(inTrash = 0, moving = 200)).copy(result = r)).actions())
        assertTrue(FreeUpAction.PUT_BACK in page(loaded(summary = aSummary(inTrash = 200, inTrashBytes = 2_000, moving = 200)).copy(result = r)).actions())
        assertFalse(FreeUpAction.PUT_BACK in page(loaded(summary = aSummary(inTrash = 0, moving = 0)).copy(result = r)).actions())
    }

    @Test
    fun aMoveThatEndedWithNoRoomToKeepTheListSaysSoWithItsCountsAndNeverDone() {
        // The engine (round 6) goes on with a full disk, puts the changed photos back and ends NO_ROOM with what the batch did.
        val r = MoveResult(MoveEnd.NO_ROOM, moved = 120, movedBytes = 120_000, notMoved = 30, changed = 2, putBack = 3, batch = "m1")
        // As the engine writes it: the earlier batches are IN_TRASH in the journal, the last one is still MOVING.
        val p = page(loaded(summary = aSummary(verified = 30, verifiedBytes = 30_000, inTrash = 80, inTrashBytes = 80_000, moving = 40)).copy(result = r))
        assertEquals("Moved 120 items to Trash.", p.headline().big)
        // The changed photos come first, straight under the headline; the ending after them.
        assertEquals(listOf(FreeUpText.changedAfterCheck(2, US), FreeUpText.MOVE_NO_ROOM), p.notes().map { it.text })
        val ending = p.notes().single { it.text == FreeUpText.MOVE_NO_ROOM }
        assertEquals(NoteTone.WARNING, ending.tone)
        assertTrue("no button offers to move again", ending.actions.isEmpty())
        assertTrue(p.texts().contains("3 changed while they were moved and were put back."))
        val said = p.notes().map { it.text } + p.texts() + listOfNotNull(p.headline().big, p.headline().sub)
        assertTrue("nothing says it is finished", said.none { it.contains("done", ignoreCase = true) || it.contains("all of", ignoreCase = true) })
    }

    @Test
    fun theRowsForACopyJustWrittenAndForPhotosSharingACopyAreSaid() {
        val kept = mapOf(KeptReason.COPY_JUST_WRITTEN to 40, KeptReason.SHARES_A_COPY to 3)
        val rows = page(loaded(offer = anOffer(kept = kept))).blocks.filterIsInstance<FreeUpBlock.Stays>().single().rows
        assertEquals(
            listOf(
                "40 backed up too recently to check",
                "3 identical to photos that have the same copy on $DRIVE. Only one of each is offered",
            ),
            rows,
        )
    }

    @Test
    fun aChangedPhotoMaySitInTrashOrStayOnThePhoneSoTheResultSaysBothAndOffersTheWayToTrashWithoutPromisingSpace() {
        // The engine counts a changed photo as changed in two cases: the last look before the request caught it (it is still on the phone), and
        // its Restore did not bring it back after it was moved (it is in Trash with no checked copy). The page cannot tell them apart.
        val r = MoveResult(MoveEnd.DONE, moved = 0, changed = 2, batch = "")
        val p = page(loaded(summary = aSummary(inTrash = 2, inTrashBytes = 1_000L)).copy(result = r))
        assertEquals(FreeUpStep.RESULT, p.step)
        assertEquals(FreeUpText.changedAfterCheck(2, US), p.notes().first().text)
        assertTrue(p.notes().first().text.contains("on this phone, or in Trash if they could not be put back"))
        assertFalse("nothing moved: no promise of space", p.texts().contains(FreeUpText.emptyTrashNow()))
        // Nothing says they are in Trash, so Open Trash is not the accent; it is there, after Done is not the first in reach.
        assertEquals(FreeUpAction.DONE, p.buttons()!!.primary!!.action)
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), p.buttons()!!.secondary.map { it.action })
        assertTrue("nothing here says they stay on the phone", p.texts().none { it.contains("changed") && it.contains("stay on this phone") })
        val none = page(loaded(summary = aSummary()).copy(result = MoveResult(MoveEnd.DONE, moved = 0, batch = "")))
        assertNull("no changed photo: no way to Trash", none.buttons()!!.primary)
    }

    @Test
    fun aMoveWhoseEarlierRequestLandedLateOffersTrashAndSaysSo() {
        val late = MoveResult(MoveEnd.DONE, moved = 0, landedEarlier = 200, notOffered = 4, batch = "")
        val p = page(loaded(summary = aSummary(inTrash = 200, inTrashBytes = 1_000_000_000L, trashEndsSec = 1_800_000_000L)).copy(result = late))
        assertEquals(FreeUpStep.RESULT, p.step)
        assertTrue(p.texts().contains("4 are not offered any more, so they were not moved: since the check they were put in an album, tagged, given a date, changed, deleted or put in Trash, or the choices are not the same."))
        assertTrue(p.texts().contains("200 more are in Trash too, from an earlier request that Android answered late."))
        assertTrue(p.texts().contains(FreeUpText.emptyTrashNow()))
        assertEquals(FreeUpAction.DONE, p.buttons()!!.primary!!.action)
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), p.buttons()!!.secondary.map { it.action })
        assertFalse("nothing of this request to put back", FreeUpAction.PUT_BACK in p.actions())
    }

    @Test
    fun theFigureUnderAMoveIsWhatIsInTrashNowWhenSomeLeftItAndTheMovesOwnWhenNoneDid() {
        val done = MoveResult(MoveEnd.DONE, moved = 200, movedBytes = 1_000_000_000L, trashEndsSec = 1_800_000_000L, batch = "m1")
        fun sub(inTrash: Int, bytes: Long) =
            page(loaded(summary = aSummary(inTrash = inTrash, inTrashBytes = bytes, trashEndsSec = 1_800_000_000L)).copy(result = done)).headline().sub
        assertEquals("1.0 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", sub(200, 1_000_000_000L))
        assertEquals("the move's own figure while all of it is there", "1.0 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", sub(260, 1_300_000_000L))
        assertEquals("nothing read in Trash yet is never said as 0 B", "1.0 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", sub(0, 0))
        assertEquals("some put back: what is there now", "600 MB is in Trash now. It will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", sub(120, 600_000_000L))
        assertEquals("headline", "Moved 200 items to Trash.", page(loaded(summary = aSummary(inTrash = 120, inTrashBytes = 1)).copy(result = done)).headline().big)
    }

    @Test
    fun theFigureUnderAMoveUsesTheCountOfTheLastPutBackOfItsOwnItemsWhenThereIsOne() {
        val done = MoveResult(MoveEnd.DONE, moved = 200, movedBytes = 1_000_000_000L, trashEndsSec = 1_800_000_000L, batch = "m1")
        // Older items are in Trash too (the journal counts 260 and 1.3 GB), yet 150 of this move's own were put back: 50 are left. The
        // journal's bytes are not this move's (they are more than the move's 1.0 GB), so only the count is said.
        val ui = loaded(summary = aSummary(inTrash = 260, inTrashBytes = 1_300_000_000L, trashEndsSec = 1_800_000_000L)).copy(result = done, putBack = PutBackNote("words", "m1", left = 50, gone = 0))
        // The headline is what is in Trash now (the engine's count of this move's own items), and the move is the line under it.
        assertEquals("50 items are still in Trash.", page(ui).headline().big)
        assertEquals("200 were moved to Trash.", page(ui).headline().sub)
        val one = page(ui.copy(putBack = PutBackNote("words", "m1", left = 1, gone = 0))).headline()
        assertEquals("1 item is still in Trash.", one.big)
        assertEquals("200 were moved to Trash.", one.sub)
        // The journal reads nothing in Trash though the engine found 50: no "0 B is in Trash now".
        assertEquals("200 were moved to Trash.", page(ui.copy(summary = aSummary(inTrash = 0, inTrashBytes = 0))).headline().sub)
        // The journal holds no more than the 50 left: its bytes are theirs, and the figure is never more than the move's own.
        val only = ui.copy(summary = aSummary(inTrash = 50, inTrashBytes = 250_000_000L, trashEndsSec = 1_800_000_000L))
        assertEquals("250 MB is in Trash now. It will be free when Trash is emptied. Android deletes these items by itself from 15 Jan. 200 were moved to Trash.", page(only).headline().sub)
        // The count of another move's put back says nothing of this one.
        assertEquals("1.0 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", page(ui.copy(putBack = PutBackNote("words", "m0", left = 50, gone = 0))).headline().sub)
        // A put back that left all of them: nothing fewer.
        assertEquals("1.0 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", page(ui.copy(putBack = PutBackNote("words", "m1", left = 200, gone = 0))).headline().sub)
        assertEquals("Moved 200 items to Trash.", page(ui.copy(putBack = PutBackNote("words", "m1", left = 200, gone = 0))).headline().big)
        // Nothing of this move left in Trash while photos are being settled (a full disk): no claim of "all put back" is made.
        val settling = page(ui.copy(putBack = PutBackNote("words", "m1", left = 0, gone = 0, movingAt = 5), summary = aSummary(moving = 5)))
        assertTrue(settling.headline().big, !settling.headline().big.contains("put back", ignoreCase = true))
    }

    // ---- Round 5 ----

    private val goneWords = "3 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on $DRIVE, as last checked."

    @Test
    fun whenSomeAreNoLongerInTrashAsTheyWereLeftThePutBackNoteOffersTheWayToTrash() {
        val note = PutBackNote("Put back 5 of 8 items. $goneWords", batch = "", left = 0, gone = 3)
        // Choose, nothing of Free up space in Trash any more: the note carries the button.
        val choose = page(loaded().copy(putBack = note))
        val n = choose.notes().single { it.text.contains("could not be put back") }
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), n.actions.map { it.action })
        // Something is in Trash and the page already has its note and button: no second Open Trash.
        val withTrash = page(loaded(summary = aSummary(inTrash = 4, inTrashBytes = 4_000)).copy(putBack = note))
        assertEquals(1, withTrash.notes().count { n -> n.actions.any { it.action == FreeUpAction.OPEN_TRASH } })
        assertTrue(withTrash.notes().single { it.text.contains("could not be put back") }.actions.isEmpty())
        // The words of nobody's "gone" alone: a put back that lost nothing has no button on its note.
        assertTrue(page(loaded().copy(putBack = PutBackNote("Put back 8 items.", "", 0, 0))).notes().single().actions.isEmpty())
    }

    @Test
    fun onTheResultPageTheWayToTrashIsTheButtonItAlreadyHasNotASecondOne() {
        val r = MoveResult(MoveEnd.DONE, moved = 8, movedBytes = 8_000, batch = "m1")
        val ui = loaded(summary = aSummary(inTrash = 5, inTrashBytes = 5_000)).copy(result = r, putBack = PutBackNote("words $goneWords", "m1", left = 5, gone = 3, inTrashAt = 5))
        val p = page(ui)
        assertEquals(FreeUpAction.DONE, p.buttons()!!.primary!!.action)
        assertEquals(1, p.actions().count { it == FreeUpAction.OPEN_TRASH })
        assertTrue(p.notes().single { it.text.contains("could not be put back") }.actions.isEmpty())
        // A result with nothing in Trash of its own (an earlier request's items): the note itself leads there.
        val none = page(ui.copy(result = MoveResult(MoveEnd.DONE, moved = 0, notMoved = 0, batch = "m1"), putBack = PutBackNote("words", "m1", 0, 3)))
        assertEquals(FreeUpAction.OPEN_TRASH, none.notes().single { it.text == "words" }.actions.single().action)
    }

    @Test
    fun aResultWithOnlyChangedPhotosInTrashAndAPutBackNoteHasOneWayToTrash() {
        val r = MoveResult(MoveEnd.DONE, moved = 0, changed = 2, batch = "")
        val p = page(loaded(summary = aSummary(inTrash = 2, inTrashBytes = 1_000L)).copy(result = r, putBack = PutBackNote("words $goneWords", "", 0, 3)))
        assertEquals(FreeUpAction.DONE, p.buttons()!!.primary!!.action)
        assertEquals("one Open Trash on the page, the button", 1, p.actions().count { it == FreeUpAction.OPEN_TRASH })
        assertTrue(p.notes().single { it.text.startsWith("words ") }.actions.isEmpty())
    }

    @Test
    fun aMoveThatSettledLateWithAPutBackNoteHasOneWayToTrashToo() {
        // The late Allow landed (nothing waits, the headline says where to look): Open Trash is the primary button, and the note of a put back
        // that lost some does not carry a second one.
        val r = MoveResult(MoveEnd.NO_ANSWER, waiting = 200, batch = "m1")
        val p = page(loaded(summary = aSummary(inTrash = 150, inTrashBytes = 1_500, moving = 0)).copy(result = r, resultInTrash = 0, putBack = PutBackNote("words $goneWords", "m1", left = 150, gone = 3, inTrashAt = 150)))
        assertEquals(FreeUpText.MAY_BE_IN_TRASH, p.headline().big)
        assertEquals(FreeUpAction.OPEN_TRASH, p.buttons()!!.primary!!.action)
        assertEquals(1, p.actions().count { it == FreeUpAction.OPEN_TRASH })
        assertTrue(p.notes().single { it.text.contains("could not be put back") }.actions.isEmpty())
    }

    @Test
    fun aButtonUnderAnEndingLineLooksDisabledWhileSomethingRuns() {
        val declined = MoveResult(MoveEnd.DECLINED, notMoved = 50, batch = "")
        val ready = loaded(summary = aSummary(verified = 50, verifiedBytes = 50_000)).copy(result = declined)
        val note = page(ready).notes().single { it.actions.any { a -> a.action == FreeUpAction.MOVE } }
        assertTrue(note.actions.single().enabled)
        val busy = page(ready.copy(busy = true)).notes().single { it.actions.any { a -> a.action == FreeUpAction.MOVE } }
        assertFalse("a second tap while busy does nothing, and the button says so", busy.actions.single().enabled)
        val lost = MoveResult(MoveEnd.LOCATION_ACCESS_LOST, notMoved = 50)
        assertFalse(page(ready.copy(result = lost, busy = true)).notes().first { it.actions.isNotEmpty() }.actions.single().enabled)
    }

    @Test
    fun everyButtonOfANoteThatAsksTheEngineLooksDisabledWhileSomethingRuns() {
        fun FreeUpPage.tryAgain() = notes().first { n -> n.actions.any { it.action == FreeUpAction.TRY_AGAIN } }.actions.single { it.action == FreeUpAction.TRY_AGAIN }
        // The offer could not be read, and the drive is not connected: both lead to Try again.
        val unread = loaded().copy(offer = null)
        val notConnected = loaded().copy(offer = null, refusal = FreeUpRefusal.NOT_CONNECTED)
        for (ui in listOf(unread, notConnected)) {
            assertTrue(page(ui).tryAgain().enabled)
            assertFalse("a second tap while busy does nothing, and the button says so", page(ui.copy(busy = true)).tryAgain().enabled)
        }
        val couldNotRead = loaded().copy(loaded = true, couldNotRead = true, offer = null)
        assertFalse(page(couldNotRead.copy(busy = true)).tryAgain().enabled)
        // A check that stopped on its own and can go on: Go on starts a check, so it looks disabled while busy too.
        val stopped = loaded(check = FreeUpCheckState(lastEnd = CheckEnd.DESTINATION_GONE), summary = aSummary(noMatch = mapOf(FreeUpWhy.COPY_MISSING to 4)).copy(verified = 0)).copy(choosing = true)
        val goOn = { ui: FreeUpUi -> page(ui).notes().first { n -> n.actions.any { it.action == FreeUpAction.GO_ON } }.actions.single { it.action == FreeUpAction.GO_ON } }
        assertTrue(goOn(stopped).enabled)
        assertFalse(goOn(stopped.copy(busy = true)).enabled)
    }

    // ---- Round 2 of the review ----

    private fun FreeUpPage.headline() = blocks.filterIsInstance<FreeUpBlock.Headline>().single()

    private fun resultPage(r: MoveResult, verified: Int = 0, inTrash: Int = 0) =
        page(loaded(summary = aSummary(verified = verified, verifiedBytes = verified * 1_000L, inTrash = inTrash, inTrashBytes = inTrash * 1_000L)).copy(result = r))

    @Test
    fun aMoveThatAndroidHasNotAnsweredIsNeverHeadlinedNothingWasMoved() {
        for (r in listOf(MoveResult(MoveEnd.NO_ANSWER), MoveResult(MoveEnd.DONE, waiting = 12), MoveResult(MoveEnd.STOPPED, notMoved = 5, waiting = 1))) {
            val h = resultPage(r, verified = 5).headline()
            assertEquals("${r.end}", "Waiting for Android", h.big)
        }
        assertEquals("Nothing was moved.", resultPage(MoveResult(MoveEnd.DECLINED, notMoved = 5), verified = 5).headline().big)
        assertEquals("Nothing new was moved.", resultPage(MoveResult(MoveEnd.DONE, landedEarlier = 4), inTrash = 4).headline().big)
        assertEquals("Moved 3 items to Trash.", resultPage(MoveResult(MoveEnd.NO_ANSWER, moved = 3, movedBytes = 3_000), inTrash = 3).headline().big)
    }

    @Test
    fun howAMoveEndedIsAnnouncedWhenItShowsButTheChooseNumberIsNot() {
        assertTrue(resultPage(MoveResult(MoveEnd.DONE, moved = 3, movedBytes = 3_000), inTrash = 3).headline().live)
        assertTrue(resultPage(MoveResult(MoveEnd.DECLINED, notMoved = 5), verified = 5).headline().live)
        assertTrue(resultPage(MoveResult(MoveEnd.NO_ANSWER, waiting = 5)).headline().live)
        assertFalse(page(loaded()).headline().live)
        assertFalse(page(loaded(summary = aSummary(verified = 5, verifiedBytes = 5_000))).headline().live)
    }

    @Test
    fun aMoveThatLeftTheRestChecksSaysHowManyMovedAndOffersTheRest() {
        val p = resultPage(MoveResult(MoveEnd.DONE, moved = 2_000, movedBytes = 2_000_000, notMoved = 500, batch = "m1"), verified = 500, inTrash = 2_000)
        val note = p.notes().first { it.text.startsWith("2,000 moved to Trash. 500") }
        assertEquals(listOf(FreeUpAction.MOVE), note.actions.map { it.action })
        assertEquals("Move 500 items to Trash", note.actions.single().label)
        assertFalse("never claims all", p.everyText().any { Regex("""\ball\b""", RegexOption.IGNORE_CASE).containsMatchIn(it) })
    }

    @Test
    fun putThemBackIsOfferedOnlyWhileSomethingIsStillInTrash() {
        val r = MoveResult(MoveEnd.DONE, moved = 3, movedBytes = 3_000, batch = "m1")
        assertTrue(FreeUpAction.PUT_BACK in resultPage(r, inTrash = 3).actions())
        assertFalse(FreeUpAction.PUT_BACK in resultPage(r, inTrash = 0).actions())
        assertFalse("a batch is needed to name them", FreeUpAction.PUT_BACK in resultPage(r.copy(batch = ""), inTrash = 3).actions())
    }

    @Test
    fun aCheckAndroidPausedThatStartsAgainSaysSoNotThatItWaitsForABackup() {
        val resuming = page(loaded(check = FreeUpCheckState(queued = true, lastEnd = CheckEnd.PAUSED, done = 5, total = 10)))
        assertEquals(FreeUpStep.CHECKING, resuming.step)
        assertEquals(FreeUpText.CHECK_RESUMING, resuming.blocks.filterIsInstance<FreeUpBlock.Progress>().single().line)
        assertEquals(FreeUpText.CHECK_RESUMING, page(loaded(check = FreeUpCheckState(queued = true, lastEnd = CheckEnd.STOPPED))).blocks.filterIsInstance<FreeUpBlock.Progress>().single().line)
        val behindABackup = page(loaded(check = FreeUpCheckState(queued = true, lastEnd = CheckEnd.BACKUP_RUNNING)))
        assertEquals(FreeUpText.CHECK_QUEUED, behindABackup.blocks.filterIsInstance<FreeUpBlock.Progress>().single().line)
        assertEquals(FreeUpText.CHECK_QUEUED, page(loaded(check = FreeUpCheckState(queued = true))).blocks.filterIsInstance<FreeUpBlock.Progress>().single().line)
    }

    @Test
    fun theChoosePageSaysCheckingMovesNothingAndTheAlreadyCheckedLineIsFromTheTextFile() {
        assertTrue(page(loaded()).texts().any { it.startsWith("Checking moves nothing.") })
        val again = page(loaded(summary = aSummary(verified = 40, verifiedBytes = 40_000)).copy(choosing = true))
        assertEquals(FreeUpText.alreadyChecked(40, US), again.notes().first { it.actions.any { a -> a.action == FreeUpAction.SEE_CHECKED } }.text)
    }

    @Test
    fun theConfirmIsOnlyBuiltByTheReadyPage() {
        val asking = loaded(summary = aSummary(verified = 5, verifiedBytes = 5_000)).copy(confirming = true)
        assertNotNull(page(asking).confirm)
        assertNull("a result hides it", page(asking.copy(result = MoveResult(MoveEnd.DECLINED, notMoved = 5))).confirm)
        assertNull("a check hides it", page(asking.copy(check = checking())).confirm)
        assertNull("a refusal hides it", page(asking.copy(refusal = FreeUpRefusal.NOT_CONNECTED)).confirm)
    }

    @Test
    fun theBlockedPageLeadsToTheRightPlaceForEachRefusal() {
        fun action(r: FreeUpRefusal, asked: Boolean = false) = page(loaded(offer = null, refusal = r).copy(locationAsked = asked)).notes().first().actions.map { it.action }
        assertEquals(listOf(FreeUpAction.ALLOW_LOCATION), action(FreeUpRefusal.LOCATION_ACCESS_OFF))
        assertEquals(listOf(FreeUpAction.SETTINGS_PAGE), action(FreeUpRefusal.LOCATION_ACCESS_OFF, asked = true))
        assertEquals(listOf(FreeUpAction.SETTINGS_PAGE), action(FreeUpRefusal.NO_PHOTO_ACCESS))
        assertEquals("Allow photo locations", FreeUpText.actionLabel(FreeUpAction.ALLOW_LOCATION))
    }
}

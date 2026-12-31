package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreSheetPageTest {
    private val uk = Locale.UK
    private val ok = RestoreCheck(photos = 100, videos = 20, bytes = 3_400_000_000, freeBytes = 21_000_000_000)

    @Test
    fun anAllowedRestoreLeadsWithTwoLinesAndOffersMobileData() {
        val page = RestoreSheetPage.of(ok, uk)
        assertEquals("Restore 120 photos and videos (3.4 GB)", page.title)
        assertEquals(listOf("They go back to the folders they came from. Nothing is replaced.", "Needs 3.4 GB. 21.0 GB free."), page.facts)
        assertTrue(page.refusals.isEmpty())
        assertEquals("Use mobile data for this restore (about 3.4 GB)", page.mobileData)
        assertEquals(listOf("Needs Wi-Fi, or turn on mobile data above."), page.footnotes)
        assertTrue(page.canRestore)
    }

    /** The promises the sheet made as paragraphs are still made, word for word, behind "More details". */
    @Test
    fun theLongerPromisesAreAllBehindMoreDetails() {
        assertEquals(listOf(RestoreText.WHERE, RestoreText.LEFT_OUT, RestoreText.NOTHING_REPLACED, RestoreText.KEEP_OPEN), RestoreSheetPage.of(ok, uk).details)
        assertEquals("Nothing on this phone is replaced. Nothing in the cloud changes.", RestoreText.NOTHING_REPLACED)
        assertEquals("Files already on this phone are left out, checked by their content.", RestoreText.LEFT_OUT)
        assertTrue(RestoreText.WHERE.contains("Pictures/Restored"))
        // A restore that cannot start says nothing about leaving the app; the other promises stay.
        val off = RestoreSheetPage.of(ok.copy(refusals = listOf(RestoreRefusal.BACKUP_RUNNING)), uk)
        assertEquals(listOf(RestoreText.WHERE, RestoreText.LEFT_OUT, RestoreText.NOTHING_REPLACED), off.details)
        assertTrue("nothing to restore, nothing to explain", RestoreSheetPage.of(ok.copy(alreadyHere = 120), uk).details.isEmpty())
        val sheet = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/RestoreSheet.kt" }.second)
        assertTrue("the sheet draws them", sheet.contains("if (p.details.isNotEmpty()) DetailsRow(RestoreText.MORE_DETAILS, p.details)"))
    }

    @Test
    fun filesAlreadyOnThePhoneAreCountedBeforeTheRoom() {
        val page = RestoreSheetPage.of(ok.copy(alreadyHere = 6), uk)
        assertEquals(listOf(RestoreText.IN_SHORT, "6 of these are already on this phone and are left out.", "Needs 3.4 GB. 21.0 GB free."), page.facts)
        assertTrue(page.canRestore)
    }

    @Test
    fun whenEverythingChosenIsAlreadyHereThereIsNothingToStart() {
        val page = RestoreSheetPage.of(ok.copy(alreadyHere = 120), uk)
        assertEquals(listOf(RestoreText.ALL_HERE), page.facts)
        assertFalse(page.canRestore)
        assertNull(page.mobileData)
        assertTrue(page.footnotes.isEmpty())
        assertEquals("Restore 120 photos and videos (3.4 GB)", page.title)
    }

    @Test
    fun nothingChosenSaysSoAndKeepsRestoreOff() {
        val page = RestoreSheetPage.of(RestoreCheck(photos = 0, videos = 0, bytes = 0, freeBytes = 5), uk)
        assertEquals("Restore", page.title)
        assertEquals(listOf(RestoreText.NOTHING), page.facts)
        assertFalse(page.canRestore)
        assertNull(page.mobileData)
    }

    @Test
    fun notEnoughRoomIsTheRefusalAndNotAlsoAFact() {
        val page = RestoreSheetPage.of(ok.copy(freeBytes = 1_200_000_000, refusals = listOf(RestoreRefusal.NO_ROOM)), uk)
        assertEquals(listOf(SheetRefusal("Needs 3.4 GB, 1.2 GB free. Choose fewer, or free up space first.", canStop = false)), page.refusals)
        assertFalse(page.facts.any { it.startsWith("Needs") })
        assertFalse(page.canRestore)
        assertNull("the network rule is of no use while Restore is off", page.mobileData)
        assertTrue(page.footnotes.isEmpty())
    }

    @Test
    fun onlyARunningBackupOffersStop() {
        val page = RestoreSheetPage.of(ok.copy(refusals = RestoreRefusal.entries.toList()), uk)
        assertEquals(RestoreRefusal.entries.size, page.refusals.size)
        assertEquals(listOf(RestoreText.BACKUP_RUNNING), page.refusals.filter { it.canStop }.map { it.text })
        assertEquals("the refusals keep the order the engine gave", RestoreText.PARTIAL_ACCESS, page.refusals.first().text)
        assertFalse(page.canRestore)
    }
}

class RestoreCardPageTest {
    private val uk = Locale.UK
    private fun page(state: RestoreState) = RestoreCardPage.of(state, uk)!!

    @Test
    fun noRestoreMeansNoCard() {
        assertNull(RestoreCardPage.of(RestoreState(), uk))
        assertNull(RestoreCardPage.of(RestoreState(RestoreStatus.IDLE, total = 5), uk))
    }

    @Test
    fun goingShowsTheCountsTheProgressAndStop() {
        val p = page(RestoreState(RestoreStatus.GOING, total = 120, restored = 34, alreadyHere = 6, bytesTotal = 3_400_000_000, bytesDone = 1_100_000_000))
        assertEquals("Restoring 34 of 120 (1.1 of 3.4 GB)", p.headline)
        assertEquals(listOf("6 already on this phone"), p.details)
        assertEquals(0.32f, p.progress!!, 0.001f)
        assertEquals(listOf(RestoreAction.STOP), p.actions)
        assertEquals(BannerTone.INFO, p.tone)
        assertEquals("Restoring, 30 percent", p.spoken)
    }

    @Test
    fun goingWithNothingAlreadyHereHasNoSecondLine() {
        assertTrue(page(RestoreState(RestoreStatus.GOING, total = 10, restored = 1)).details.isEmpty())
    }

    @Test
    fun aPauseOffersContinueAndClear() {
        for (status in listOf(RestoreStatus.PAUSED_NETWORK, RestoreStatus.PAUSED_SYSTEM, RestoreStatus.PAUSED_BACKUP, RestoreStatus.CANNOT_TELL, RestoreStatus.NO_ROOM)) {
            val p = page(RestoreState(status, total = 120, restored = 34, needBytes = 640_000_000))
            assertEquals("$status", listOf(RestoreAction.CONTINUE, RestoreAction.CLEAR), p.actions)
            assertNull("$status", p.progress)
        }
        assertEquals(BannerTone.WARNING, page(RestoreState(RestoreStatus.NO_ROOM, total = 120, needBytes = 640_000_000)).tone)
        assertEquals(BannerTone.INFO, page(RestoreState(RestoreStatus.PAUSED_NETWORK, total = 120)).tone)
        assertEquals("Stopped: this phone needs 640 MB more for the next file.", page(RestoreState(RestoreStatus.NO_ROOM, needBytes = 640_000_000)).headline)
    }

    @Test
    fun aBackupThatGotInFirstWaitsForContinueAndAPhoneThatCannotTellIsAWarning() {
        val backup = page(RestoreState(RestoreStatus.PAUSED_BACKUP, total = 120, restored = 30, alreadyHere = 4))
        assertEquals("Paused: a backup got in first. Tap Continue when it is done. 86 left.", backup.headline)
        assertEquals("a pause that goes on by a tap is not a warning", BannerTone.INFO, backup.tone)
        assertEquals(backup.headline, backup.spoken)
        val tell = page(RestoreState(RestoreStatus.CANNOT_TELL, total = 120, restored = 30, alreadyHere = 4))
        assertTrue(tell.headline, tell.headline.startsWith("Paused: the phone did not answer, or access to photos or their locations changed. Tap Continue"))
        assertEquals("access may need putting right first", BannerTone.WARNING, tell.tone)
        assertEquals("the try again of its words is Continue: Try again would requeue failed items only", listOf(RestoreAction.CONTINUE, RestoreAction.CLEAR), tell.actions)
    }

    @Test
    fun noStatusShowsItsOwnNameOnScreen() {
        for (status in RestoreStatus.entries.filter { it != RestoreStatus.IDLE }) {
            val p = page(RestoreState(status, total = 10, restored = 1, inTrash = 1, needBytes = 5, refused = com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NOT_ALLOWED, failed = mapOf(RestoreWhy.MISSING to 1)))
            val shown = (listOf(p.headline, p.spoken) + p.details + p.actions.map { it.label }).joinToString(" ")
            for (name in RestoreStatus.entries.map { it.name } + RestoreWhy.entries.map { it.name }) {
                assertFalse("$status shows $name: $shown", Regex("""\b$name\b""").containsMatchIn(shown))
            }
            assertFalse("$status: no enum spelling on screen: $shown", Regex("""\b[A-Z]{2,}_[A-Z_]+\b""").containsMatchIn(shown))
        }
    }

    /** A new restore waits until the one on the card is cleared: every card but a going one can be cleared, so none is a dead end. */
    @Test
    fun everyCardThatIsNotGoingCanBeCleared() {
        for (status in RestoreStatus.entries - RestoreStatus.IDLE - RestoreStatus.GOING) {
            for (backup in listOf(true, false)) {
                val p = RestoreCardPage.of(RestoreState(status, total = 10, restored = 4, failed = mapOf(RestoreWhy.DAMAGED to 1), refused = CloudWhy.NOT_ALLOWED), uk, canOpenBackup = backup)!!
                assertTrue("$status: ${p.actions}", RestoreAction.CLEAR in p.actions)
            }
        }
    }

    /** Review of 28 Dec: Clear sat beside Continue with no question, and it deletes the files not finished yet; a run that did not stop said nothing. */
    @Test
    fun clearAsksFirstWhenTheRestoreDidNotFinishAndSaysWhenItDidNotStop() {
        for (status in RestoreStatus.entries - RestoreStatus.IDLE) {
            val p = RestoreCardPage.of(RestoreState(status, total = 10, restored = 4, failed = mapOf(RestoreWhy.DAMAGED to 1), refused = CloudWhy.NOT_ALLOWED), uk)!!
            val unfinished = status != RestoreStatus.DONE && status != RestoreStatus.GOING
            assertEquals("$status", unfinished, p.clearAsks)
        }
        assertFalse("a clean end: nothing is left to delete", page(RestoreState(RestoreStatus.DONE, total = 3, restored = 3)).clearAsks)
        assertEquals("The restore did not stop. Try again.", RestoreText.DID_NOT_STOP)
        assertEquals("the words of setup and Stop using", com.markfoundry.gallery.ui.backup.CloudText.RESTORE_DID_NOT_STOP, RestoreText.DID_NOT_STOP)
        assertTrue(RestoreText.CLEAR_ASK_BODY.contains("Files not finished yet are deleted") && RestoreText.CLEAR_ASK_BODY.contains("Files restored so far stay"))
        val said = RestoreStatus.STOPPED to RestoreText.DID_NOT_STOP
        assertEquals(RestoreText.DID_NOT_STOP, RestoreCardPage.heldOn(said, RestoreStatus.STOPPED))
        assertEquals("gone with the next change of the card", null, RestoreCardPage.heldOn(said, RestoreStatus.GOING))
        assertEquals(null, RestoreCardPage.heldOn(null, RestoreStatus.STOPPED))
        val card = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/RestoreCard.kt" }.second)
        assertTrue("asks first", card.contains("RestoreAction.CLEAR -> if (page.clearAsks) asking = true else clear()"))
        assertTrue("the question's Clear clears", card.substringAfter("if (asking) {").let { it.contains("asking = false\n                    clear()") && it.contains("RestoreText.CLEAR_ASK_BODY") })
        assertTrue("the answer is read", card.contains("scope.launch { if (!restore.clearNow()) said = restore.state.value.status to RestoreText.DID_NOT_STOP }"))
        assertFalse("no Clear that does not answer", card.contains("restore.clear()"))
        assertTrue("shown on the card it was said on", card.contains("RestoreCardPage.heldOn(said, state.status)?.let { why ->") && card.contains("LaunchedEffect(state.status) { if (said?.first != state.status) said = null }"))
    }

    /** The card's Continue and Try again ask the network first and say why when the restore may not use it; the sheet's Restore asks it and the destination. */
    @Test
    fun theTapsThatQueueWorkAskTheNetworkFirstAndSayWhy() {
        val card = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/RestoreCard.kt" }.second)
        for (call in listOf("restore.continueNow()", "restore.retryFailed()")) {
            assertTrue(call, card.contains("val held = RestoreText.network(restore.networkNow(state.allowMetered), atStart = false)\n                                    said = held?.let { state.status to it }\n                                    if (held == null) $call"))
        }
        val sheet = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/RestoreSheet.kt" }.second)
        val tap = sheet.substring(sheet.indexOf("val why = RestoreText.network(restore.networkNow(mobileData), atStart = true) ?: beginCheck?.cannotBegin()"))
        assertTrue("asked before anything is queued", tap.indexOf("restore.start(ids, mobileData)") > 0 && tap.substringBefore("restore.start(").contains("if (why == null) {"))
        assertTrue("the words stay in the sheet", sheet.contains("notStarted = why") && sheet.contains("notStarted?.let { why ->"))
        // Emulator, Dot: the card's words are set as its other lines are.
        val held = card.substringAfter("RestoreCardPage.heldOn(said, state.status)?.let { why ->").substringBefore("\n            }")
        assertTrue(held.contains("style = if (dot) MaterialTheme.typography.bodySmall.mono() else MaterialTheme.typography.bodySmall"))
        // Emulator, font 2.0: the words at the end of the scrolled facts were off screen, so the tap seemed to do nothing.
        val beside = sheet.indexOf("\n            notStarted?.let { why ->")
        assertTrue("beside the button, at the sheet's own level and not in the scrolled facts", beside > sheet.indexOf(".verticalScroll(") && beside < sheet.indexOf("\n            Button("))
        val check = sheet.substring(sheet.indexOf("suspend fun cannotBegin()"))
        assertTrue("the destination as the run opens it", check.indexOf("RestoreWiring.open(") > 0)
    }

    /** One filled button at most, on a warning only, and never Clear: every card's other buttons are text buttons, Clear last. */
    @Test
    fun onlyAWarningsFirstActionIsFilledAndClearNeverIs() {
        for (status in RestoreStatus.entries - RestoreStatus.IDLE) {
            val p = page(RestoreState(status, total = 10, restored = 4, failed = mapOf(RestoreWhy.DAMAGED to 1), refused = CloudWhy.NOT_ALLOWED))
            val filled = p.actions.filterIndexed { i, a -> RestoreCardPage.leads(i, a, p.tone) }
            assertTrue("$status: $filled", filled.size <= 1 && RestoreAction.CLEAR !in filled)
            assertEquals("$status", p.tone == BannerTone.WARNING && p.actions.first() != RestoreAction.CLEAR, filled.isNotEmpty())
            if (RestoreAction.CLEAR in p.actions) assertEquals("$status: Clear is last", RestoreAction.CLEAR, p.actions.last())
        }
        assertEquals(listOf(RestoreAction.CONTINUE), page(RestoreState(RestoreStatus.NO_ROOM, total = 9, needBytes = 5)).let { p -> p.actions.filterIndexed { i, a -> RestoreCardPage.leads(i, a, p.tone) } })
        assertTrue("a pause is no warning: text buttons only", page(RestoreState(RestoreStatus.PAUSED_NETWORK, total = 9)).let { p -> p.actions.indices.none { RestoreCardPage.leads(it, p.actions[it], p.tone) } })
    }

    @Test
    fun aStopByTheUserOffersContinueAndClear() {
        val p = page(RestoreState(RestoreStatus.STOPPED, total = 120, restored = 34))
        assertEquals("Stopped. Restored 34 of 120.", p.headline)
        assertEquals(listOf(RestoreAction.CONTINUE, RestoreAction.CLEAR), p.actions)
    }

    @Test
    fun aRefusalStopsWithItsWordsAndLeadsToBackUp() {
        val p = page(RestoreState(RestoreStatus.REFUSED, total = 120, restored = 34, refused = CloudWhy.NOT_ALLOWED))
        assertTrue(p.headline.startsWith("Stopped. " + CloudLibraryText.refusedTitle(CloudWhy.NOT_ALLOWED)))
        assertEquals("put right in Back up, Continue goes on", listOf(RestoreAction.CONTINUE, RestoreAction.OPEN_BACKUP, RestoreAction.CLEAR), p.actions)
        assertEquals(BannerTone.WARNING, p.tone)
        val bad = page(RestoreState(RestoreStatus.BAD_ANSWERS, total = 120))
        assertEquals(listOf(RestoreAction.CLEAR), bad.actions)
        assertEquals(BannerTone.WARNING, bad.tone)
    }

    @Test
    fun onTheBackUpPageItselfTheCardHasNoOpenBackUp() {
        val refused = RestoreState(RestoreStatus.REFUSED, total = 120, restored = 34, refused = CloudWhy.NOT_ALLOWED)
        assertEquals(listOf(RestoreAction.CONTINUE, RestoreAction.CLEAR), RestoreCardPage.of(refused, uk, canOpenBackup = false)!!.actions)
        // Everything else is the same card.
        for (status in RestoreStatus.entries) {
            val s = RestoreState(status, total = 10, restored = 4, failed = mapOf(RestoreWhy.DAMAGED to 1), refused = CloudWhy.NOT_ALLOWED)
            val there = RestoreCardPage.of(s, uk, canOpenBackup = false) ?: continue
            assertEquals(status.name, RestoreCardPage.of(s, uk)!!.actions - RestoreAction.OPEN_BACKUP, there.actions)
        }
    }

    @Test
    fun aCleanEndOffersClearOnly() {
        val p = page(RestoreState(RestoreStatus.DONE, total = 120, restored = 114, alreadyHere = 6))
        assertEquals("Restored 114. 6 were already on this phone.", p.headline)
        assertTrue("the end says it in the headline", p.details.isEmpty())
        assertEquals(listOf(RestoreAction.CLEAR), p.actions)
        assertEquals(BannerTone.INFO, p.tone)
        assertNull(p.progress)
    }

    @Test
    fun anEndWithFailuresOffersToShowThemTryAgainAndClear() {
        val p = page(RestoreState(RestoreStatus.DONE, total = 120, restored = 116, failed = mapOf(RestoreWhy.DAMAGED to 4), failedIds = listOf("a", "b", "c", "d")))
        assertEquals(listOf(RestoreAction.SHOW_THEM, RestoreAction.TRY_AGAIN, RestoreAction.CLEAR), p.actions)
        assertEquals(BannerTone.WARNING, p.tone)
        assertEquals("Restored 116. 4 could not be restored: 4 are damaged in the cloud.", p.headline)
    }

    @Test
    fun whatIsInTrashIsSaidInEveryStateThatHasACard() {
        for (status in RestoreStatus.entries.filter { it != RestoreStatus.IDLE }) {
            val p = page(RestoreState(status, total = 10, restored = 1, inTrash = 2))
            assertTrue("$status", p.details.any { it.startsWith("2 are in Trash on this phone") })
        }
        assertEquals("1 is in Trash on this phone, left out. Restoring from Trash is the better way back.", page(RestoreState(RestoreStatus.DONE, total = 1, inTrash = 1)).details.single())
    }

    @Test
    fun filesWhoseDateCouldNotBeKeptAreCountedInEveryStateThatHasACard() {
        for (status in RestoreStatus.entries.filter { it != RestoreStatus.IDLE }) {
            val p = page(RestoreState(status, total = 10, restored = 4, datesNotKept = 3))
            assertTrue("$status", "The original date of 3 could not be kept." in p.details)
        }
        assertTrue("none, no line", page(RestoreState(RestoreStatus.DONE, total = 10, restored = 10)).details.isEmpty())
        val both = page(RestoreState(RestoreStatus.DONE, total = 10, restored = 7, inTrash = 2, datesNotKept = 1))
        assertEquals(listOf("2 are in Trash on this phone, left out. Restoring from Trash is the better way back.", "The original date of 1 could not be kept."), both.details)
    }

    @Test
    fun everyStatusButIdleHasAHeadlineAndAButton() {
        for (status in RestoreStatus.entries.filter { it != RestoreStatus.IDLE }) {
            val p = page(RestoreState(status, total = 10, restored = 1))
            assertTrue("$status", p.headline.isNotBlank() && p.actions.isNotEmpty())
        }
    }
}

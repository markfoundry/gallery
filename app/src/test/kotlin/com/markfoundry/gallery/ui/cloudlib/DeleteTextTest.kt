package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.cloud.removal.DeleteAsked
import com.markfoundry.gallery.backup.cloud.removal.DeleteCancelled
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.backup.cloud.removal.DeleteResult
import com.markfoundry.gallery.backup.cloud.removal.DeleteWait
import com.markfoundry.gallery.backup.cloud.removal.DeletesState
import com.markfoundry.gallery.backup.cloud.removal.HeldItem
import com.markfoundry.gallery.backup.cloud.removal.HeldKind
import com.markfoundry.gallery.backup.cloud.removal.HeldList
import com.markfoundry.gallery.ui.backup.CloudText
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRow
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.ListRows
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words of Delete from cloud, per state: each sentence says what is erased, when, and what stays, and none says more than is true. */
class DeleteTextTest {
    private val uk = Locale.UK
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L
    private fun id(n: Int) = n.toString(16).padStart(64, '0')
    private fun items(onPhone: Int, notOnPhone: Int, size: Long = 100_000_000L) =
        (0 until onPhone + notOnPhone).map { DeleteItem(id(it), size, isVideo = false, onPhone = it < onPhone) }

    @Test
    fun theSheetSaysHowManyHowMuchWhatStaysTheHoldAndWhatIsPermanent() {
        val p = DeleteSheetPage.of(items(onPhone = 9, notOnPhone = 3), librarySize = 1_000, firstDelete = false, locale = uk)
        assertEquals("Delete 12 items from the cloud?", p.title)
        assertEquals(
            listOf(
                "12 items, 1.2 GB.",
                "They leave your cloud library on every device.",
                "9 are on this phone too. Those copies stay.",
                "They are kept in \"Deleted from cloud\" for 30 days. Until then you can put them back.",
                "After 30 days or more they are erased from your cloud and 1.2 GB is freed. That is permanent.",
            ),
            p.facts,
        )
        assertEquals(listOf("3 of them are not on this phone. After 30 days they cannot be got back."), p.warnings)
        assertEquals(12, p.count)
        assertEquals(3, p.notOnPhone)
        assertEquals("Type 12 to confirm", p.typeLabel)
        assertEquals("Delete 12 from cloud", p.button)
        assertTrue("nothing is erased by the tap, and it says so", DeleteText.NOTHING_YET in p.details)
        assertTrue(DeleteText.NOT_BACKED_UP_AGAIN in p.details)
    }

    @Test
    fun theWarningsAreSaidOnlyWhenTrue() {
        val allHere = DeleteSheetPage.of(items(4, 0), 1_000, firstDelete = false, locale = uk)
        assertEquals(emptyList<String>(), allHere.warnings)
        assertTrue("They are all on this phone too. Those copies stay." in allHere.facts)
        val noneHere = DeleteSheetPage.of(items(0, 4), 1_000, firstDelete = false, locale = uk)
        assertEquals(listOf("None of them is on this phone. After 30 days they cannot be got back."), noneHere.warnings)
        assertEquals(
            "no copy is promised to stay",
            listOf(
                "4 items, 400 MB.", "They leave your cloud library on every device.",
                "They are kept in \"Deleted from cloud\" for 30 days. Until then you can put them back.",
                "After 30 days or more they are erased from your cloud and 400 MB is freed. That is permanent.",
            ),
            noneHere.facts,
        )
        val one = DeleteSheetPage.of(items(0, 1), 1_000, firstDelete = true, locale = uk)
        assertEquals("Delete 1 item from the cloud?", one.title)
        assertEquals(listOf("It is not on this phone. After 30 days it cannot be got back.", DeleteText.FIRST_DELETE), one.warnings)
        assertTrue("It leaves your cloud library on every device." in one.facts)
        val oneHere = DeleteSheetPage.of(items(1, 0), 1_000, firstDelete = false, locale = uk)
        assertTrue("It is on this phone too. That copy stays." in oneHere.facts)
        val large = DeleteSheetPage.of(items(300, 0), 1_000, firstDelete = false, locale = uk)
        assertEquals(listOf("This is a large part of your backup (300 of 1,000)."), large.warnings)
    }

    @Test
    fun theRedButtonNeedsTheTypedCountAndNothingChosenHasNoWayOn() {
        val p = DeleteSheetPage.of(items(1_100, 100), 5_000, firstDelete = false, locale = uk)
        assertEquals("the number as it must be typed, with no grouping", "Type 1200 to confirm", p.typeLabel)
        assertFalse(p.mayConfirm(""))
        assertFalse(p.mayConfirm("12"))
        assertFalse(p.mayConfirm("1,200"))
        assertTrue(p.mayConfirm("1200"))
        val none = DeleteSheetPage.of(emptyList(), 5_000, firstDelete = false, locale = uk)
        assertEquals(listOf(DeleteText.NOTHING_CHOSEN), none.facts)
        for (typed in listOf("", "0", "1")) assertFalse(typed, none.mayConfirm(typed))
        // An id handed twice is one item: the count typed is the count deleted.
        val twice = DeleteSheetPage.of(items(2, 0) + items(2, 0), 5_000, firstDelete = false, locale = uk)
        assertEquals(2, twice.count)
        assertTrue(twice.mayConfirm("2"))
    }

    @Test
    fun aRefusalSaysNothingWasDeleted() {
        assertEquals("That could not be done now. Nothing was deleted. Try again in a moment.", DeleteText.refused(DeleteAsked.Refused()))
        assertTrue(DeleteText.refused(DeleteAsked.Refused(CloudWhy.NEWER_FORMAT)).endsWith(". Nothing was deleted."))
    }

    @Test
    fun aRefusalBecauseSomeAlreadyWaitSaysHowManyAndNeverToTryAgain() {
        // One id that an earlier request names refuses the whole request, and a second try is refused the same way.
        assertEquals("3 of these already wait for an earlier request. Nothing was changed.", DeleteText.refused(DeleteAsked.Refused(alreadyAsked = 3), uk))
        assertEquals("1 of these already waits for an earlier request. Nothing was changed.", DeleteText.refused(DeleteAsked.Refused(alreadyAsked = 1), uk))
        assertEquals("1,200 of these already wait for an earlier request. Nothing was changed.", DeleteText.refused(DeleteAsked.Refused(alreadyAsked = 1_200), uk))
        for (n in 1..3) assertFalse(DeleteText.refused(DeleteAsked.Refused(alreadyAsked = n), uk).contains("again", ignoreCase = true))
        // The list of deleted items answers a put back and an erase the same way.
        assertEquals("saved", DeleteText.asked(DeleteAsked.Saved(1), "saved", uk))
        assertEquals("1 of these already waits for an earlier request. Nothing was changed.", DeleteText.asked(DeleteAsked.Refused(alreadyAsked = 1), "saved", uk))
        assertEquals(DeleteText.NOT_ASKED, DeleteText.asked(DeleteAsked.Refused(), "saved", uk))
        assertEquals(DeleteText.NOT_ASKED, DeleteText.asked(DeleteAsked.Refused(CloudWhy.NO_CONNECTION), "saved", uk))
    }

    @Test
    fun whatARunHasStartedOnIsNeverSaidToBeOnlySavedOnThisPhone() {
        fun card(s: DeletesState) = DeleteCardPage.of(s, uk)!!
        // A run stored the line and lost the cloud before it settled: the item is deleted on every device, and the card must not say "is sent when".
        val begun = card(DeletesState(waitingDeletes = 1, begunDeletes = 1))
        assertEquals("A request to delete or erase 1 item was started and may be applied in your cloud already. It is finished when your cloud can be reached on Wi-Fi.", begun.text)
        assertFalse("saved on this phone" in begun.text || "It is sent" in begun.text)
        assertEquals(
            "A request to delete or erase 2 items is saved on this phone. It is sent when the backup or restore has finished. " +
                "A request to delete or erase 3 items was started and may be applied in your cloud already. It is finished when the backup or restore has finished.",
            card(DeletesState(waitingDeletes = 5, begunDeletes = 3, cancellable = 2, wait = DeleteWait.BUSY)).text,
        )
        // Never more than what waits.
        assertEquals(card(DeletesState(waitingDeletes = 2, begunDeletes = 2)).text, card(DeletesState(waitingDeletes = 2, begunDeletes = 9)).text)
    }

    @Test
    fun theCardSaysWhatWaitsAndForWhat() {
        fun card(s: DeletesState) = DeleteCardPage.of(s, uk)
        assertNull(card(DeletesState()))
        val waiting = card(DeletesState(waitingDeletes = 12, cancellable = 12))!!
        assertEquals("A request to delete or erase 12 items is saved on this phone. It is sent when your cloud can be reached on Wi-Fi.", waiting.text)
        assertTrue(waiting.canCancel)
        assertFalse(waiting.isResult)
        assertEquals(BannerTone.NEUTRAL, waiting.tone)
        assertEquals("A request to delete or erase 1 item is saved on this phone. It is sent when the backup or restore has finished.", card(DeletesState(waitingDeletes = 1, wait = DeleteWait.BUSY))!!.text)
        assertFalse("a run has started on them: no cancel", card(DeletesState(waitingDeletes = 1, wait = DeleteWait.BUSY))!!.canCancel)
        assertEquals("A request to delete or erase 3 items is saved on this phone. It is sent later. Waiting for your cloud to give its time.", card(DeletesState(waitingDeletes = 3, wait = DeleteWait.TIME))!!.text)
        assertEquals("A request to delete or erase 3 items is saved on this phone. It is sent later. Waiting for your cloud to confirm a change.", card(DeletesState(waitingDeletes = 3, wait = DeleteWait.CONFIRM))!!.text)
        val cannot = card(DeletesState(waitingDeletes = 3, wait = DeleteWait.CANNOT, refused = CloudWhy.NEWER_FORMAT))!!
        assertTrue(cannot.text.startsWith("A request to delete or erase 3 items is saved on this phone. It is sent when your cloud can be used again. "))
        assertEquals(BannerTone.WARNING, cannot.tone)
        assertEquals(
            "A request to delete or erase 2 items is saved on this phone. It is sent when your cloud can be reached on Wi-Fi. 1 item will be put back in the cloud when your cloud can be reached on Wi-Fi.",
            card(DeletesState(waitingDeletes = 2, waitingPutBacks = 1))!!.text,
        )
        // What waits is said before an older result.
        assertFalse(card(DeletesState(waitingDeletes = 2, result = DeleteResult(held = 9)))!!.isResult)
    }

    @Test
    fun cancelIsOfferedOnlyForWhatItTakesBackAndSaysWhatItLeavesAlone() {
        fun card(s: DeletesState) = DeleteCardPage.of(s, uk)!!
        // A put back that waits is never Cancel's: with nothing else waiting there is no button, and nothing is said of one.
        val putBack = card(DeletesState(waitingPutBacks = 2))
        assertFalse(putBack.canCancel)
        assertEquals("2 items will be put back in the cloud when your cloud can be reached on Wi-Fi.", putBack.text)
        // Beside a delete that can be taken back, the card says the button is for the delete alone.
        val both = card(DeletesState(waitingDeletes = 2, waitingPutBacks = 1, cancellable = 2))
        assertTrue(both.canCancel)
        assertEquals(
            "A request to delete or erase 2 items is saved on this phone. It is sent when your cloud can be reached on Wi-Fi. 1 item will be put back in the cloud when your cloud can be reached on Wi-Fi. " +
                "Cancel takes back the delete only. A put back is not cancelled.",
            both.text,
        )
        // A run has started on every delete: no button, so nothing is said about it.
        val started = card(DeletesState(waitingDeletes = 2, waitingPutBacks = 1, cancellable = 0))
        assertFalse(started.canCancel)
        assertFalse(DeleteText.CANCEL_KEEPS_PUT_BACKS in started.text)
        assertFalse(DeleteText.CANCEL_KEEPS_PUT_BACKS in card(DeletesState(waitingDeletes = 2, cancellable = 2)).text)
    }

    @Test
    fun aCancelThatCameTooLateSaysItStartedAndNeverToTryAgain() {
        assertNull("everything was taken back: the card shows it", DeleteText.cancelSaid(DeleteCancelled(cancelled = 3)))
        assertEquals("It already started, so it cannot be taken back. You can put it back after.", DeleteText.cancelSaid(DeleteCancelled(0, startedDeletes = 1)))
        assertEquals("They already started, so they cannot be taken back. You can put them back after.", DeleteText.cancelSaid(DeleteCancelled(1, startedDeletes = 2)))
        // An erase has no undo: nothing is promised of it.
        assertEquals("It already started, so it cannot be taken back.", DeleteText.cancelSaid(DeleteCancelled(0, startedErases = 1)))
        assertEquals("They already started, so they cannot be taken back. What was deleted can be put back after.", DeleteText.cancelSaid(DeleteCancelled(0, startedDeletes = 1, startedErases = 1)))
        for (n in 0..3) for (m in 0..3) assertFalse("a second try can never work", DeleteText.alreadyStarted(n, m).orEmpty().contains("again", ignoreCase = true))
        // Only when the saved requests could not be opened at all is a second try worth it.
        assertEquals("Could not cancel now. Nothing was changed. Try again in a moment.", DeleteText.cancelSaid(null))
    }

    @Test
    fun theResultSaysWhatWasDoneAndErasedOnlyOfWhatIsGone() {
        fun words(r: DeleteResult) = DeleteText.result(r, uk)
        assertEquals(listOf("Deleted 12 items from the cloud. They stay held for 30 days or more. After that 340 MB is freed in your cloud."), words(DeleteResult(held = 12, heldBytes = 340_000_000)))
        assertEquals(listOf("Deleted 1 item from the cloud. It stays held for 30 days or more. After that it is erased."), words(DeleteResult(held = 1)))
        assertEquals(listOf("3 items will be erased from your cloud. That takes a day or more."), words(DeleteResult(erasing = 3)))
        assertEquals(listOf("Erased 5 items from your cloud. 120 MB is freed."), words(DeleteResult(erased = 5, erasedBytes = 120_000_000)))
        assertEquals(listOf("Erased 5 items from your cloud."), words(DeleteResult(erased = 5)))
        assertEquals(
            listOf(
                "Put 2 items back in the cloud.",
                "1 item was put back on another device and was not erased.",
                "2 items were erased on another device and were not put back.",
                "1 item was erased before it could be put back.",
                "3 items could no longer be put back.",
            ),
            words(DeleteResult(putBack = 2, putBackElsewhere = 1, erasedElsewhere = 2, erasedBefore = 1, tooLate = 3)),
        )
        val hidden = words(DeleteResult(cannotErase = true))
        assertEquals(listOf(DeleteText.CANNOT_ERASE), hidden)
        assertTrue("still stored" in hidden.single())
        assertFalse(hidden.single().startsWith("Erased"))
        assertEquals(listOf(DeleteText.ERASE_PAUSED), words(DeleteResult(erasePaused = true)))
        assertNull("a run that did nothing has no card", DeleteCardPage.of(DeletesState(result = DeleteResult()), uk))
        val card = DeleteCardPage.of(DeletesState(result = DeleteResult(held = 12, heldBytes = 340_000_000)), uk)!!
        assertTrue(card.isResult)
        assertEquals(BannerTone.NEUTRAL, card.tone)
        assertEquals(BannerTone.WARNING, DeleteCardPage.of(DeletesState(result = DeleteResult(tooLate = 1)), uk)!!.tone)
    }

    private fun held(n: Int, kind: HeldKind, pa: Long = now + 12 * day, size: Long? = null, video: Boolean? = null, phoneKey: String? = null, again: Boolean = false, asked: Boolean = false) =
        HeldItem(id(n), now - day, pa, kind, size, video, phoneKey, again, asked)

    @Test
    fun theListSaysWhereEachItemIsAndOffersOnlyWhatCanBeDone() {
        val list = HeldList(
            known = true,
            items = listOf(
                held(1, HeldKind.HELD, size = 2_100_000, video = false, phoneKey = "k"),
                held(2, HeldKind.HELD, pa = now + 1),
                held(3, HeldKind.BEING_ERASED, pa = now - 1, video = true),
                held(4, HeldKind.DUE, pa = now - 2 * day),
                held(5, HeldKind.KEPT, pa = now - 2 * day),
                held(6, HeldKind.ERASED_ON_PHONE, phoneKey = "k"),
                held(7, HeldKind.ERASED_ON_PHONE, phoneKey = "k", again = true),
                held(8, HeldKind.HELD, asked = true),
            ),
        )
        val p = HeldPage.of(list, now, locale = uk)
        assertEquals("Items here are erased from your cloud after 30 days or more.", p.top)
        assertNull(p.message)
        assertNull(p.banner)
        assertEquals(
            listOf(
                "Kept for about 12 more days, then erased", "Kept for about 1 more day, then erased", "Being erased. It can still be put back.", "Being erased", "Kept for now, and may be erased after about a day. Put it back to keep it.",
                "Erased from the cloud. Still on this phone.", "Erased from the cloud. Backed up again at the next backup.", "A request for this item is waiting.",
            ),
            p.rows.map { it.kind },
        )
        assertEquals("2.1 MB, on this phone", p.rows[0].facts)
        assertNull("nothing is said of a phone copy this phone does not know of", p.rows[1].facts)
        assertEquals("Photo, 2.1 MB, on this phone, Kept for about 12 more days, then erased", p.rows[0].label)
        assertEquals("Video, Being erased. It can still be put back.", p.rows[2].label)
        assertEquals("Item, Being erased", p.rows[3].label)
        // put back, erase now, back up again
        assertEquals(
            listOf(listOf(true, true, false), listOf(true, true, false), listOf(true, false, false), listOf(false, false, false), listOf(true, true, false), listOf(false, false, true), listOf(false, false, false), listOf(false, false, false)),
            p.rows.map { listOf(it.putBack, it.eraseNow, it.backUpAgain) },
        )
        assertEquals("Erase now takes exactly what can be erased now", listOf(id(1), id(2), id(5)), DeletedGrid.toErase(list.items).map { it.id })
    }

    @Test
    fun aWaitingEraseNowIsNotSaidToBeDeletedLater() {
        // A delete and an "Erase now" wait in one count; an item asked to be erased now is deleted already. No sentence says "will be deleted".
        for (w in DeleteWait.entries) {
            val said = DeleteText.waiting(DeletesState(waitingDeletes = 3, wait = w), uk)!!
            assertTrue(said, said.startsWith("A request to delete or erase 3 items is saved on this phone. It is sent "))
            assertFalse(said, "will be deleted" in said || "will be erased" in said)
        }
    }

    @Test
    fun withAKeyThatCanOnlyHideTheSheetAndTheCardPromiseNoErasure() {
        // An earlier run found that the key cannot erase files: the remembered fact is read when the sheet and the card are built.
        val sheet = DeleteSheetPage.of(items(onPhone = 9, notOnPhone = 3), librarySize = 1_000, firstDelete = false, cannotErase = true, locale = uk)
        assertEquals("After 30 days they stay hidden and still stored in your cloud. The key this app uses cannot erase files, so no space is freed.", sheet.facts.last())
        assertEquals(DeleteText.CANNOT_ERASE, sheet.warnings.first())
        for (s in sheet.facts) assertFalse(s, "erased" in s || " MB is freed" in s || " GB is freed" in s || "permanent" in s)
        assertEquals("After 30 days it stays hidden and still stored in your cloud. The key this app uses cannot erase files, so no space is freed.", DeleteText.after(1, 5, 30, uk, cannotErase = true))
        // The card of a run that deleted and did not look for items to erase itself (its own result does not say the key cannot erase).
        val run = DeleteResult(held = 12, heldBytes = 340_000_000, erasing = 2)
        val words = DeleteText.result(run, uk, cannotErase = true)
        assertEquals(
            listOf(
                "Deleted 12 items from the cloud. They stay held for 30 days or more. They stay hidden and still stored after that.",
                "2 items stay hidden in your cloud and are not erased.",
                DeleteText.CANNOT_ERASE,
            ),
            words,
        )
        for (s in words.dropLast(1)) assertFalse(s, "freed" in s || "will be erased" in s)
        assertEquals("the run's own word is enough", words, DeleteText.result(run.copy(cannotErase = true), uk))
        val card = DeleteCardPage.of(DeletesState(result = run), uk, cannotErase = true)!!
        assertEquals(BannerTone.WARNING, card.tone)
        assertTrue(card.text.endsWith(DeleteText.CANNOT_ERASE))
        // Nothing of the fact is said by a result it does not concern.
        assertEquals(listOf("Put 2 items back in the cloud."), DeleteText.result(DeleteResult(putBack = 2), uk, cannotErase = true))
    }

    @Test
    fun noDayOfErasureIsPromised() {
        assertEquals("Items here are erased from your cloud after 30 days or more.", DeleteText.heldTop(30))
        assertEquals("Items here are hidden on every device. They stay stored in your cloud.", DeleteText.heldTop(30, cannotErase = true))
        assertTrue(DeleteText.after(2, 5, 30, uk).startsWith("After 30 days or more they are erased"))
        assertTrue("30 days or more" in DeleteText.result(DeleteResult(held = 1), uk).single())
        assertEquals(DeleteText.heldTop(30, cannotErase = true), HeldPage.of(HeldList(known = true, cannotErase = true), now, locale = uk).top)
    }

    @Test
    fun beingErasedIsSaidOnlyWhileARunCanErase() {
        val due = listOf(held(4, HeldKind.HELD), held(1, HeldKind.BEING_ERASED, pa = now - 1), held(2, HeldKind.DUE, pa = now - 2 * day), held(3, HeldKind.DUE, pa = now - 2 * day, phoneKey = "k", again = true))
        fun kinds(list: HeldList, state: DeletesState? = null) = HeldPage.of(list, now, state, locale = uk).rows.map { it.kind }
        assertEquals(
            listOf("Kept for about 12 more days, then erased", "Being erased. It can still be put back.", "Being erased", "Being erased. Backed up again at the next backup."),
            kinds(HeldList(known = true, items = due)),
        )
        // The key can only hide (the list's own fact, or the last run's).
        val key = listOf(
            "Kept for about 12 more days. This key cannot erase files.", "Hidden, waiting. This key cannot erase files. It can still be put back.",
            "Hidden, waiting. This key cannot erase files.", "Hidden, waiting. This key cannot erase files. Backed up again at the next backup.",
        )
        assertEquals(key, kinds(HeldList(known = true, items = due, cannotErase = true)))
        assertEquals(key, kinds(HeldList(known = true, items = due), DeletesState(result = DeleteResult(cannotErase = true))))
        // Erasing is paused, or the cloud refused the last run.
        val paused = kinds(HeldList(known = true, items = due), DeletesState(result = DeleteResult(erasePaused = true)))
        assertEquals("Hidden, waiting. Part of your cloud's list cannot be read. It can still be put back.", paused[1])
        assertEquals("Hidden, waiting. Part of your cloud's list cannot be read.", paused[2])
        assertEquals("an item in its hold is not erased by any run yet", "Kept for about 12 more days, then erased", paused[0])
        val refused = kinds(HeldList(known = true, items = due), DeletesState(wait = DeleteWait.CANNOT, refused = CloudWhy.WRONG_KEY))
        assertEquals("Hidden, waiting. Your cloud cannot be used now.", refused[2])
        for (rows in listOf(key, paused, refused)) for (s in rows) assertFalse(s, "Being erased" in s)
        assertEquals("Item, Hidden, waiting. This key cannot erase files.", HeldPage.of(HeldList(known = true, items = due, cannotErase = true), now, locale = uk).rows[2].label)
    }

    @Test
    fun theFirstDeleteWarningPromisesNoUpdateThatIsNotOut() {
        assertEquals(
            "After this, older versions of the app and other apps that use this cloud cannot open this backup until they are updated. An update may not be out yet.",
            DeleteText.FIRST_DELETE,
        )
        assertFalse("must be updated" in DeleteText.FIRST_DELETE)
    }

    @Test
    fun aListNotReadWholeShowsNothingAndOffersNothing() {
        val unknown = HeldPage.of(HeldList(known = false, items = listOf(held(1, HeldKind.HELD))), now, locale = uk)
        assertEquals(DeleteText.HELD_UNKNOWN, unknown.message)
        assertEquals(emptyList<HeldRow>(), unknown.rows)
        val empty = HeldPage.of(HeldList(known = true), now, locale = uk)
        assertEquals("Nothing is waiting to be erased.", empty.message)
        assertEquals(DeleteText.CANNOT_ERASE, HeldPage.of(HeldList(known = true, cannotErase = true), now, locale = uk).banner)
    }

    @Test
    fun theEraseStepSaysItCannotBeUndoneAndNeedsTheTypedCount() {
        val chosen = listOf(held(1, HeldKind.HELD, phoneKey = "k"), held(2, HeldKind.HELD), held(3, HeldKind.KEPT))
        val p = ErasePage.of(chosen, cannotErase = false, locale = uk)
        assertEquals("Erase 3 items from your cloud?", p.title)
        assertEquals(listOf("This cannot be undone. Erasing takes a day or more.", "For 2 of them no copy was found on this phone."), p.lines)
        assertEquals("Erase 3", p.button)
        assertFalse(p.mayConfirm(""))
        assertFalse(p.mayConfirm("2"))
        assertTrue(p.mayConfirm("3"))
        assertFalse("nothing chosen", ErasePage.of(emptyList(), false, uk).mayConfirm("0"))
        // A key that cannot erase: the words never say erase.
        val hide = ErasePage.of(chosen.take(1), cannotErase = true, locale = uk)
        assertEquals("Hide 1 item in your cloud?", hide.title)
        assertEquals(listOf("It will still be stored. This key cannot erase files."), hide.lines)
        assertEquals("one item is Confirm or Cancel", "Confirm", hide.button)
        assertTrue(hide.mayConfirm(""))
    }

    @Test
    fun noSentenceUsesTheProvidersWordOrALongDash() {
        val all = buildList {
            val p = DeleteSheetPage.of(items(2, 2), 10, firstDelete = true, locale = uk)
            addAll(p.facts + p.warnings + p.details + listOf(p.title, p.typeLabel, p.button))
            addAll(DeleteText.result(DeleteResult(1, 1, 30, 1, 1, 1, 1, 1, 1, 1, 1, cannotErase = true, erasePaused = true), uk))
            for (w in DeleteWait.entries) add(DeleteText.waiting(DeletesState(1, 1, wait = w, refused = CloudWhy.WRONG_KEY), uk)!!)
            addAll(listOf(DeleteText.HELD_UNKNOWN, DeleteText.HELD_EMPTY, DeleteText.heldTop(30), DeleteText.NOT_ASKED, DeleteText.NOT_CANCELLED, DeleteText.CANCEL_KEEPS_PUT_BACKS, DeleteText.alreadyStarted(1, 0)!!, DeleteText.alreadyStarted(2, 2)!!, DeleteText.alreadyStarted(0, 2)!!, DeleteText.ASKED_AGAIN, DeleteText.askedErase(2, uk), DeleteText.askedPutBack(2, uk)))
        }
        for (s in all) {
            assertFalse(s, "bucket" in s.lowercase())
            assertFalse(s, '—' in s || '–' in s)
        }
    }

    @Test
    fun aDeletionThatCannotBeReadIsSaidInTheLibraryEvenWhenEveryFileIsShown() {
        val rows = ListRows(listOf(LibraryRow(id(1), 1, 10, "image/jpeg")))
        val health = LibraryHealth(badLines = 2, objects = ObjectsCheck.CHECKED, damagedDeletes = 2)
        val page = CloudLibraryPage.of(LibraryState.Ready(rows, health, 0, fresh = true), locale = uk)
        assertEquals("2 deletions in the list could not be read, so some items deleted from the cloud may still show here.", page.banner?.text)
        assertEquals(BannerTone.WARNING, page.banner?.tone)
        assertEquals("1 deletion in the list could not be read, so some items deleted from the cloud may still show here.", CloudLibraryText.damagedDeletes(1, uk))
        assertNull(CloudLibraryPage.of(LibraryState.Ready(rows, LibraryHealth(objects = ObjectsCheck.CHECKED), 0, fresh = true), locale = uk).banner)
    }

    @Test
    fun aRunSaysWhatItLeftOutAsDeletedOnlyWithAMessageThatIsShownAnyway() {
        val clean = BackupResult(BackupEnd.Complete, copied = 3, alreadyThere = 0, failed = 0, skipped = 0, remaining = 0, bytes = 10)
        assertNull("a run that went as hoped stays quiet", BackupMessages.finish(clean.copy(removed = 2), "cloud", uk, cloud = true))
        assertEquals("2 files were not backed up because they were deleted from the cloud.", BackupMessages.removed(clean.copy(removed = 2), uk))
        assertEquals("1 file was not backed up because it was deleted from the cloud.", BackupMessages.removed(clean.copy(removed = 1), uk))
        val both = BackupMessages.finish(clean.copy(removed = 1, duplicates = 1, duplicateBytes = 4_200_000), "cloud", uk, cloud = true)!!
        assertTrue(both.body.endsWith("was skipped (4.2 MB). 1 file was not backed up because it was deleted from the cloud."))
    }

    @Test
    fun theConsentSheetSaysDeleteRequestsAreSentAndNothingIsErasedUnasked() {
        val body = CloudText.consentBody("s3.example.invalid", "photos")
        assertTrue(body, "requests to delete the items you chose are sent, and nothing is erased unless you ask." in body)
        assertTrue(body.indexOf(CloudText.WHAT_DELETING_SENDS) < body.indexOf("Nothing is sent or read until you allow this"))
    }

    @Test
    fun aKeptItemIsNotSaidToBeErasedWithAKeyThatCannotErase() {
        val kept = HeldItem("a".repeat(64), 1, 2, HeldKind.KEPT)
        assertEquals("Kept. This key cannot erase files. Put it back to restore it.", DeleteText.kind(kept, 3, DeleteText.NotErasing.KEY))
        assertEquals("Kept for now, and may be erased after about a day. Put it back to keep it.", DeleteText.kind(kept, 3))
    }
}

package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpKinds
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.KeptReason
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.PutBackResult
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.ScanCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The words of the most serious screen of the app. They are plain, they say what happens to the photos, what stays and how to undo it,
 * and they name "the only copy" before anything moves.
 */
class FreeUpTextTest {
    private val drive = DRIVE

    /** Every sentence the screens can say, for the sweeps below (one of each kind, none left out). */
    private fun everyText(): List<String> = buildList {
        val r = MoveResult(MoveEnd.DONE, moved = 3, movedBytes = 5_000_000, trashEndsSec = 1_800_000_000L, notMoved = 2, changed = 1, inUse = 1, copyMissing = 1, alreadyInTrash = 1, putBack = 1, waiting = 1, batch = "m1", notOffered = 1, landedEarlier = 1)
        for (reason in KeptReason.entries) add(FreeUpText.kept(reason, 5, drive, 30, US))
        add(FreeUpText.changedAfterCheck(1, US))
        add(FreeUpText.changedAfterCheck(18, US))
        add(FreeUpText.putBackFindsThem(1))
        add(FreeUpText.waitingSettled(2))
        add(FreeUpText.inTrash(5_000_000_000L, 1_800_000_000L, UTC, US, howToDelete = false))
        add(FreeUpText.putBackDone(PutBackResult(200, 200, 0), US, changed = 2))
        for (reason in FreeUpRefusal.entries) add(FreeUpText.refusal(reason, drive))
        for (end in CheckEnd.entries) FreeUpText.checkEnded(end, 12, drive, US)?.let(::add)
        for (end in MoveEnd.entries) FreeUpText.moveEnded(r.copy(end = end), drive, 1_800_000_000_000L, UTC, US)?.let(::add)
        for (why in FreeUpWhy.entries) add(FreeUpText.why(why, drive))
        for (a in FreeUpAction.entries) add(FreeUpText.actionLabel(a, 9_790, US))
        for (kinds in FreeUpKinds.entries) add(FreeUpText.kindsLabel(kinds))
        for (status in ManageStatus.entries) FreeUpText.mediaManagement(status, 9_790, US)?.let(::add)
        for (days in listOf(7, 30, 90, 365)) {
            add(FreeUpText.ageTitle(days))
            add(FreeUpText.ageLabel(days))
        }
        addAll(FreeUpText.leftLines(r, drive, US))
        add(FreeUpText.chooseLead(9_812, drive, US))
        add(FreeUpText.explain(drive))
        add(FreeUpText.onlyCopy(drive))
        add(FreeUpText.cardNote(drive))
        add(FreeUpText.readyOnlyCopy(drive, 9_790, US))
        add(FreeUpText.readyOnlyCopy(drive, 1, US))
        add(FreeUpText.emptyTrashNow())
        add(FreeUpText.moveTitle(9_790, US))
        add(FreeUpText.moveBody(drive))
        add(FreeUpText.matchHeadline(9_790, US))
        add(FreeUpText.canLeave(41_000_000_000L, US))
        add(FreeUpText.noMatch(22, US))
        add(FreeUpText.nothingMatched(drive))
        add(FreeUpText.checkedUntil(1_800_000_000_000L, UTC, US))
        add(FreeUpText.willBeFree(41_000_000_000L, 1_800_000_000L, UTC, US))
        add(FreeUpText.BACKUP_PAGE_ROW)
        add(FreeUpText.inTrashNowWillBeFree(40_000_000_000L, 1_800_000_000L, UTC, US))
        add(FreeUpText.stillInTrashHeadline(50, US))
        add(FreeUpText.wereMoved(9_790, US))
        add(FreeUpText.recentCopiesHowTo(drive))
        add(FreeUpText.CHECK_QUEUED_WHY)
        add(FreeUpText.emptyTrashNow())
        add(FreeUpText.movedHeadline(9_790, US))
        add(FreeUpText.nothingMoved())
        add(FreeUpText.putBackDone(PutBackResult(5, 8, 3), US))
        add(FreeUpText.putBackDone(PutBackResult(5, 8, 0, gone = 3), US))
        add(FreeUpText.putBackDone(PutBackResult(2, 8, 3, gone = 3), US))
        add(FreeUpText.putBackDone(PutBackResult(0, 3, 3), US, stalled = true))
        add(FreeUpText.backingUpAgain(5, US))
        add(FreeUpText.inTrash(41_000_000_000L, 1_800_000_000L, UTC, US))
        add(FreeUpText.freedLine(9_790, 41_000_000_000L, US))
        add(FreeUpText.freedHeadline(9_790, 41_000_000_000L, US))
        add(FreeUpText.freedOnlyCopy(drive))
        add(FreeUpText.freedOnlyCopy(drive, 1_799_000_000_000L..1_800_000_000_000L, UTC, US))
        add(FreeUpText.phoneFree(63_000_000_000L, US))
        add(FreeUpText.freedHowToGetBack(drive))
        add(FreeUpText.freedInTrash(3, US))
        add(FreeUpText.nothingBackedUp(drive))
        add(FreeUpText.nothingMoreToFree(drive))
        add(FreeUpText.nothingEligible(mapOf(KeptReason.RECENT to 3, KeptReason.FAVOURITE to 1, KeptReason.ID_DATA to 2), 30))
        add(FreeUpText.moving(2_000, 9_790, US))
        add(FreeUpText.checking(1_204, 9_812, US))
        FreeUpText.cardStatus(1_204 to 9_812, 0, 0, 0, drive, US)?.let(::add)
        FreeUpText.cardStatus(null, 41_000_000_000L, 0, 0, drive, US)?.let(::add)
        FreeUpText.cardStatus(null, 0, 41_000_000_000L, 0, drive, US)?.let(::add)
        FreeUpText.cardStatus(null, 0, 0, 41_000_000_000L, drive, US)?.let(::add)
        addAll(
            listOf(
                FreeUpText.TITLE, FreeUpText.FREED_TITLE, FreeUpText.CHECK_NOTE, FreeUpText.STAYS_HEADING, FreeUpText.CHOICES_HEADING, FreeUpText.KINDS_TITLE,
                FreeUpText.FOLDERS_TITLE, FreeUpText.FOLDERS_SHEET_TITLE, FreeUpText.FOLDERS_SHEET_BODY, FreeUpText.KEEP_FAVORITES, FreeUpText.KEEP_FAVORITES_BODY,
                FreeUpText.KEEP_PRIVATE, FreeUpText.KEEP_PRIVATE_BODY, FreeUpText.ALWAYS_KEPT, FreeUpText.COULD_NOT_READ, FreeUpText.COULD_NOT_READ_LIST, FreeUpText.COULD_NOT_READ_SHEET, FreeUpText.MAY_BE_IN_TRASH, FreeUpText.waitingSettled(), FreeUpText.MOVE_STOPPED, FreeUpText.MOVE_STOPPED_NOTE, FreeUpText.putBackFindsThem(), FreeUpText.LOCATION_FIRST, FreeUpText.BACKUP_WAIT,
                FreeUpText.CHECKING_NOTE, FreeUpText.CHECK_QUEUED, FreeUpText.CHECK_PAUSED, FreeUpText.CHECK_NO_ROOM, FreeUpText.MOVE_NO_ROOM, FreeUpText.MOVING_NOTE, FreeUpText.STOPPING, FreeUpText.NO_ANSWER,
                FreeUpText.stillMoving(200, US), FreeUpText.stillMoving(1, US), FreeUpText.NO_MATCH_TITLE, FreeUpText.NO_MATCH_BODY, FreeUpText.FREED_EMPTY,
            ),
        )
        for (reason in Reason.entries) FreeUpText.pausedLine(ScanCondition.Paused(reason))?.let(::add)
    }

    @Test
    fun noTextIsBlank() {
        for (t in everyText()) assertTrue("blank text", t.isNotBlank())
    }

    @Test
    fun noEmDashNoEmojiNoJokesNoUrgency() {
        val urgency = Regex("""(?i)\b(hurry|now or never|last chance|limited time|don't miss|act fast|only \d+ left)\b""")
        for (t in everyText()) {
            assertFalse("em or en dash in: $t", '—' in t || '–' in t)
            assertTrue("emoji or symbol in: $t", t.codePoints().noneMatch { it > 0x2FFF })
            assertFalse("urgency in: $t", urgency.containsMatchIn(t))
            assertFalse("an exclamation in: $t", '!' in t)
        }
    }

    @Test
    fun nothingAboutPeopleOrRecognising() {
        val words = Regex("""(?i)\b(face|faces|person|people|recogni\w*)\b""")
        for (t in everyText()) assertFalse("a word about people in: $t", words.containsMatchIn(t))
    }

    @Test
    fun theAppSaysFavouritesAndNeverTheUsSpelling() {
        for (t in everyText()) assertFalse("the app says Favourites: $t", t.contains("avorite"))
        assertEquals("212 favourites", FreeUpText.kept(KeptReason.FAVOURITE, 212, drive, 30, US))
        assertEquals("1 favourite", FreeUpText.kept(KeptReason.FAVOURITE, 1, drive, 30, US))
    }

    @Test
    fun theAppNameComesFromAppInfoOnly() {
        assertTrue(FreeUpText.explain(drive).startsWith("${AppInfo.NAME} reads each copy"))
        assertTrue(FreeUpText.LOCATION_FIRST.contains(AppInfo.NAME))
        assertTrue(FreeUpText.refusal(FreeUpRefusal.NO_GRANT, drive).startsWith("${AppInfo.NAME} can no longer open"))
    }

    @Test
    fun chooseSaysWhatWillHappenAndWhatIsTheOnlyCopyBeforeAnythingIsAsked() {
        assertEquals("9,812 photos and videos to check, backed up on Backup SSD", FreeUpText.chooseLead(9_812, drive, US))
        assertEquals("1 photo or video to check, backed up on Backup SSD", FreeUpText.chooseLead(1, drive, US))
        assertEquals(
            "${AppInfo.NAME} reads each copy on Backup SSD and compares it with the photo on this phone. Only photos whose copy matches go to Trash. Nothing else changes.",
            FreeUpText.explain(drive),
        )
        assertEquals(
            "Photos stay in Trash for 30 days, and you can put them back. When Trash is emptied, the copy on Backup SSD is the only copy.",
            FreeUpText.onlyCopy(drive),
        )
        assertEquals("If Backup SSD is a memory card in this phone, the copy is lost with the phone.", FreeUpText.cardNote(drive))
        assertEquals("Check 9,812 copies", FreeUpText.checkButton(9_812, US))
        assertEquals("Check 1 copy", FreeUpText.checkButton(1, US))
    }

    @Test
    fun theKeptRowsAreThePlainCountsOfDesign23() {
        assertEquals("1,340 from the last 30 days", FreeUpText.kept(KeptReason.RECENT, 1_340, drive, 30, US))
        assertEquals("96 in your albums, tagged or with a date you set", FreeUpText.kept(KeptReason.ID_DATA, 96, drive, 30, US))
        assertEquals("41 in private folders", FreeUpText.kept(KeptReason.PRIVATE_FOLDER, 41, drive, 30, US))
        assertEquals("18 not backed up as they are now", FreeUpText.kept(KeptReason.NOT_BACKED_UP_AS_NOW, 18, drive, 30, US))
        assertEquals("7 changed in the last day", FreeUpText.kept(KeptReason.CHANGED_TODAY, 7, drive, 30, US))
        assertEquals(
            "40 backed up too recently to check",
            FreeUpText.kept(KeptReason.COPY_JUST_WRITTEN, 40, drive, 30, US),
        )
        assertEquals("1 identical to a photo that has the same copy on Backup SSD. Only one of them is offered", FreeUpText.kept(KeptReason.SHARES_A_COPY, 1, drive, 30, US))
        assertEquals("12 identical to photos that have the same copy on Backup SSD. Only one of each is offered", FreeUpText.kept(KeptReason.SHARES_A_COPY, 12, drive, 30, US))
        assertEquals("5 from the last year", FreeUpText.kept(KeptReason.RECENT, 5, drive, 365, US))
        assertEquals("3 from the last 7 days", FreeUpText.kept(KeptReason.RECENT, 3, drive, 7, US))
    }

    @Test
    fun theChoicesNameTheAgeThePickersAndTheFolders() {
        assertEquals("Keep the last 30 days", FreeUpText.ageTitle(30))
        assertEquals("Keep the last year", FreeUpText.ageTitle(365))
        assertEquals(listOf("7 days", "30 days", "90 days", "1 year"), listOf(7, 30, 90, 365).map(FreeUpText::ageLabel))
        assertEquals("All 5 backed-up folders", FreeUpText.foldersSummary(5, 5, US))
        assertEquals("2 of 5 backed-up folders", FreeUpText.foldersSummary(2, 5, US))
        assertEquals("No folders chosen", FreeUpText.foldersSummary(0, 5, US))
        assertEquals("All 1 backed-up folder", FreeUpText.foldersSummary(1, 1, US))
    }

    @Test
    fun nothingEligibleNamesOnlyTheReasonsThatApply() {
        assertEquals(
            "Everything backed up is from the last 30 days, a favourite, or in your albums, tagged or with a date you set.",
            FreeUpText.nothingEligible(mapOf(KeptReason.RECENT to 3, KeptReason.FAVOURITE to 1, KeptReason.ID_DATA to 2), 30),
        )
        assertEquals("Everything backed up is from the last 30 days.", FreeUpText.nothingEligible(mapOf(KeptReason.RECENT to 3), 30))
        assertEquals("Everything backed up is from the last 90 days or a favourite.", FreeUpText.nothingEligible(mapOf(KeptReason.RECENT to 3, KeptReason.FAVOURITE to 1), 90))
        assertEquals("Nothing backed up can leave this phone right now.", FreeUpText.nothingEligible(emptyMap(), 30))
    }

    @Test
    fun everyRefusalSaysWhatToDo() {
        assertEquals("Back up to a USB drive or a memory card first. Free up space removes only photos with a checked copy on one.", FreeUpText.refusal(FreeUpRefusal.NO_DESTINATION, drive))
        assertEquals(
            "Backup SSD is on this phone. A copy here does not free space. Back up to a USB drive or a memory card.",
            FreeUpText.refusal(FreeUpRefusal.ON_THIS_PHONE, drive),
        )
        assertEquals("Backup SSD is not connected. Plug it in to check the copies.", FreeUpText.refusal(FreeUpRefusal.NOT_CONNECTED, drive))
        assertEquals(
            "${AppInfo.NAME} can no longer open Backup SSD. Choose it again on the Back up page.",
            FreeUpText.refusal(FreeUpRefusal.NO_GRANT, drive),
        )
        assertEquals(
            "Allow photo locations first. Without it ${AppInfo.NAME} cannot read the photos exactly as they are.",
            FreeUpText.refusal(FreeUpRefusal.LOCATION_ACCESS_OFF, drive),
        )
        assertEquals("Finish adding to the Vault first.", FreeUpText.refusal(FreeUpRefusal.VAULT_IMPORT_OPEN, drive))
        assertEquals("Waiting for the backup to finish. This page looks again by itself.", FreeUpText.refusal(FreeUpRefusal.BACKUP_RUNNING, drive))
        assertEquals(
            "This backup folder is inside Android/ on the drive, which Android empties with the app it belongs to. Choose another folder for the backup.",
            FreeUpText.refusal(FreeUpRefusal.IN_ANDROID_FOLDER, drive),
        )
        // A bucket whose saved settings or key cannot be used now (BucketText has the rest of a bucket's refusals).
        assertEquals("Your bucket cannot be used now. Open Back up to see why.", FreeUpText.refusal(FreeUpRefusal.CLOUD_DESTINATION, drive))
        assertEquals(FreeUpAction.BACK_UP_PHOTOS, FreeUpText.refusalAction(FreeUpRefusal.IN_ANDROID_FOLDER))
        assertEquals(FreeUpAction.BACK_UP_PHOTOS, FreeUpText.refusalAction(FreeUpRefusal.CLOUD_DESTINATION))
        // The only refusal with nothing to tap is the one that passes by itself.
        assertEquals(listOf(FreeUpRefusal.BACKUP_RUNNING), FreeUpRefusal.entries.filter { FreeUpText.refusalAction(it) == null })
        assertEquals(FreeUpAction.TRY_AGAIN, FreeUpText.refusalAction(FreeUpRefusal.NOT_CONNECTED))
        assertEquals(FreeUpAction.BACK_UP_PHOTOS, FreeUpText.refusalAction(FreeUpRefusal.NO_DESTINATION))
        assertEquals(FreeUpAction.ALLOW_LOCATION, FreeUpText.refusalAction(FreeUpRefusal.LOCATION_ACCESS_OFF))
        assertEquals(FreeUpAction.SETTINGS_PAGE, FreeUpText.refusalAction(FreeUpRefusal.LOCATION_ACCESS_OFF, locationAsked = true))
    }

    @Test
    fun aBlankDriveNameReadsAsYourBackupDrive() {
        assertEquals("Your backup drive is not connected. Plug it in to check the copies.", FreeUpText.refusal(FreeUpRefusal.NOT_CONNECTED, ""))
        assertTrue(FreeUpText.refusal(FreeUpRefusal.ON_THIS_PHONE, "  ").startsWith("Your backup drive is on this phone."))
        // In the middle of a sentence it stays as it is.
        assertTrue(FreeUpText.refusal(FreeUpRefusal.NO_GRANT, "").contains("can no longer open your backup drive."))
    }

    @Test
    fun aCheckThatStoppedSaysWhyAndHowToGoOn() {
        assertEquals(
            "Stopped: Backup SSD was disconnected. 1,204 copies were checked. Plug it back in to go on.",
            FreeUpText.checkEnded(CheckEnd.DESTINATION_GONE, 1_204, drive, US),
        )
        assertEquals("Stopped: Backup SSD was disconnected. 1 copy was checked. Plug it back in to go on.", FreeUpText.checkEnded(CheckEnd.DESTINATION_GONE, 1, drive, US))
        assertTrue(FreeUpText.checkCanGoOn(CheckEnd.DESTINATION_GONE))
        assertEquals(listOf(CheckEnd.DESTINATION_GONE), CheckEnd.entries.filter { FreeUpText.checkCanGoOn(it) })
        assertEquals("The backup destination changed. Check again.", FreeUpText.checkEnded(CheckEnd.DESTINATION_CHANGED, 0, drive, US))
        assertEquals("The check stopped: Free up space could not save its record. If this phone is low on room, free some, then check again.", FreeUpText.checkEnded(CheckEnd.NO_ROOM, 0, drive, US))
        // The endings that need no note.
        for (end in listOf(null, CheckEnd.DONE, CheckEnd.STOPPED, CheckEnd.PAUSED, CheckEnd.BACKUP_RUNNING, CheckEnd.REFUSED)) assertNull("$end", FreeUpText.checkEnded(end, 0, drive, US))
    }

    @Test
    fun readySaysHowManyMatchAndWhatHappensNext() {
        assertEquals("9,790 copies match.", FreeUpText.matchHeadline(9_790, US))
        assertEquals("1 copy matches.", FreeUpText.matchHeadline(1, US))
        assertEquals("41.0 GB can leave this phone.", FreeUpText.canLeave(41_000_000_000L, US))
        assertEquals("22 copies do not match. Those photos stay on this phone.", FreeUpText.noMatch(22, US))
        assertEquals("1 copy does not match. That photo stays on this phone.", FreeUpText.noMatch(1, US))
        assertEquals(
            "Move sends up to 9,790 photos and videos on this phone to Trash. They stay there 30 days and you can put them back. When Trash is emptied, Backup SSD holds the only copy. Keep it safe.",
            FreeUpText.readyOnlyCopy(drive, 9_790, US),
        )
        assertEquals(
            "Move sends this photo or video on this phone to Trash, unless something changed since its check. It stays in Trash 30 days and you can put it back. When Trash is emptied, Backup SSD holds the only copy. Keep it safe.",
            FreeUpText.readyOnlyCopy(drive, 1, US),
        )
        assertEquals("To get the space now, delete them in Trash. Emptying Trash also deletes anything else in it.", FreeUpText.emptyTrashNow())
        assertEquals("Checked until 15 Jan, 8:00 AM. After that, check them again before moving.", FreeUpText.checkedUntil(1_800_000_000_000L, UTC, US).replace(" ", " "))
    }

    @Test
    fun theLabelsAndTheLinesOfRoundElevenAreSaidAsWritten() {
        assertEquals("See them", FreeUpText.actionLabel(FreeUpAction.FREED_UP))
        assertEquals("Open Back up", FreeUpText.actionLabel(FreeUpAction.BACK_UP_PHOTOS))
        assertEquals("Open Drives and folders", FreeUpText.actionLabel(FreeUpAction.DRIVES))
        assertEquals("64 backed up too recently to check", FreeUpText.kept(KeptReason.COPY_JUST_WRITTEN, 64, drive, 30, US))
        assertEquals(
            "To check the ones backed up too recently, restart the phone, or unplug Backup SSD and plug it in again while Free up space is open. A copy must also be a day old.",
            FreeUpText.recentCopiesHowTo(drive),
        )
        assertEquals("Waiting to start", FreeUpText.CHECK_QUEUED)
        assertEquals("If a backup is running, the check starts after it.", FreeUpText.CHECK_QUEUED_WHY)
        assertEquals("Waiting for the backup to finish. This page looks again by itself.", FreeUpText.BACKUP_WAIT)
        assertEquals("90 more are in Trash too, from an earlier request that Android answered late.", FreeUpText.leftLines(MoveResult(MoveEnd.DONE, landedEarlier = 90), drive, US).single())
        // The day Trash starts to be emptied, never "emptied on", and the time a check lasts until.
        assertEquals(
            "5 items stay on this phone, checked until 15 Jan, 8:00 AM.",
            FreeUpText.moveEnded(MoveResult(MoveEnd.DECLINED, notMoved = 5), drive, 1_800_000_000_000L, UTC, US),
        )
    }

    @Test
    fun theConfirmNamesTheOnlyCopyAndNothingIsPreTicked() {
        assertEquals("Move 9,790 items to Trash?", FreeUpText.moveTitle(9_790, US))
        assertEquals("Move 1 item to Trash?", FreeUpText.moveTitle(1, US))
        val body = FreeUpText.moveBody(drive)
        // Short paragraphs: how long and how to undo it, then the only copy, then what was checked.
        assertEquals(
            listOf(
                "They go to Trash for 30 days. Until Trash is emptied you can put them back.",
                "After that Backup SSD holds the only copy. Keep it safe.",
                "Each one was checked against its copy on Backup SSD. Favourites and photos in private folders are moved too if you chose to check them.",
            ),
            body.split("\n\n"),
        )
        assertEquals("Move to Trash", FreeUpText.actionLabel(FreeUpAction.CONFIRM_MOVE))
        assertEquals("Cancel", FreeUpText.actionLabel(FreeUpAction.CANCEL_MOVE))
        // One noun for what leaves the phone, in the button, the title and the result: items. "Copies" are what is on the drive.
        assertEquals("Move 9,790 items to Trash", FreeUpText.actionLabel(FreeUpAction.MOVE, 9_790, US))
        assertEquals("Move 1 item to Trash", FreeUpText.actionLabel(FreeUpAction.MOVE, 1, US))
    }

    @Test
    fun theMediaManagementLineSaysHowManyTimesAndroidWillAsk() {
        assertEquals(
            "Android asks you to allow this once for every 200 items, about 49 times in all. Allow media management to skip that.",
            FreeUpText.mediaManagement(ManageStatus.NOT_ALLOWED, 9_790, US),
        )
        // Android 11 has no such access: the second sentence is left out.
        assertEquals("Android asks you to allow this once for every 200 items, about 49 times in all.", FreeUpText.mediaManagement(ManageStatus.UNSUPPORTED, 9_790, US))
        assertEquals("Android asks you to allow this once.", FreeUpText.mediaManagement(ManageStatus.UNSUPPORTED, 150, US))
        assertEquals("Media management is allowed, so Android will not ask for each batch.", FreeUpText.mediaManagement(ManageStatus.ALLOWED, 9_790, US))
        assertEquals(49, FreeUpText.batches(9_790))
        assertEquals(1, FreeUpText.batches(200))
        assertEquals(2, FreeUpText.batches(201))
        assertEquals(0, FreeUpText.batches(0))
    }

    @Test
    fun theResultSaysWhereTheItemsAreAndWhenAndroidEmptiesThem() {
        assertEquals("Moved 9,790 items to Trash.", FreeUpText.movedHeadline(9_790, US))
        assertEquals("41.0 GB will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", FreeUpText.willBeFree(41_000_000_000L, 1_800_000_000L, UTC, US))
        assertEquals("41.0 GB will be free when Trash is emptied.", FreeUpText.willBeFree(41_000_000_000L, 0, UTC, US))
        assertEquals("40.0 GB is in Trash now. It will be free when Trash is emptied. Android deletes these items by itself from 15 Jan.", FreeUpText.inTrashNowWillBeFree(40_000_000_000L, 1_800_000_000L, UTC, US))
        assertEquals("40.0 GB is in Trash now. It will be free when Trash is emptied.", FreeUpText.inTrashNowWillBeFree(40_000_000_000L, 0, UTC, US))
        assertEquals("50 items are still in Trash.", FreeUpText.stillInTrashHeadline(50, US))
        assertEquals("1 item is still in Trash.", FreeUpText.stillInTrashHeadline(1, US))
        assertEquals("9,790 were moved to Trash.", FreeUpText.wereMoved(9_790, US))
        assertEquals("To get the space now, delete them in Trash. Emptying Trash also deletes anything else in it.", FreeUpText.emptyTrashNow())
        // There is no "empty now" in Free up space: the Trash screen does that.
        assertTrue(FreeUpAction.entries.none { FreeUpText.actionLabel(it, 1, US).contains("Empty") })
    }

    @Test
    fun theRoundSixWordsAreSaidAsWritten() {
        assertEquals(
            "200 photos are waiting for Android's answer. If its dialog is open, answer it. They are on this phone or in Trash. Open Free up space again in a few minutes.",
            FreeUpText.stillMoving(200, US),
        )
        assertEquals(
            "1 photo is waiting for Android's answer. If its dialog is open, answer it. It is on this phone or in Trash. Open Free up space again in a few minutes.",
            FreeUpText.stillMoving(1, US),
        )
        assertEquals("The move stopped.", FreeUpText.moveStoppedHeadline(waitingNow = false))
        assertEquals("Waiting for Android", FreeUpText.moveStoppedHeadline(waitingNow = true))
        // The engine's move id is not known here, so no sentence promises that Trash shows which photos are the move's.
        assertEquals(
            "An error stopped the move. Some photos may be in Trash now, but this page cannot tell which. Open Trash to look.",
            FreeUpText.MOVE_STOPPED_NOTE,
        )
        assertEquals("Some photos may be in Trash now.", FreeUpText.MAY_BE_IN_TRASH)
        assertEquals("Put them back puts back this move's photos that are in Trash as they were moved.", FreeUpText.putBackFindsThem())
        assertEquals("Put them back puts back this move's photos that are in Trash as they were moved. It does not put back the changed ones.", FreeUpText.putBackFindsThem(1))
        assertEquals("The ones that were waiting for Android may be in Trash too. Put them back puts back this move's photos that are in Trash as they were moved.", FreeUpText.waitingSettled())
        assertEquals("The ones that were waiting for Android may be in Trash too. Put them back puts back this move's photos that are in Trash as they were moved. It does not put back the changed ones.", FreeUpText.waitingSettled(2))
        for (said in listOf(FreeUpText.MOVE_STOPPED_NOTE, FreeUpText.MAY_BE_IN_TRASH, FreeUpText.waitingSettled(), FreeUpText.NO_ANSWER)) {
            assertFalse(said, said.contains("to see which") || said.contains("settled"))
        }
        assertEquals("Could not read the list. Leave this page and open it again.", FreeUpText.COULD_NOT_READ_LIST)
        assertEquals("Could not read the list. Close this and open it again.", FreeUpText.COULD_NOT_READ_SHEET)
        // Photos still being settled are not said to be "of this move" (the journal can hold others'), and the way to tap again is
        // offered only when this tap put some back.
        assertEquals(
            "Put back 200 items. Some photos are still being settled. Put them back again once they are in Trash as they were moved.",
            FreeUpText.putBackDone(PutBackResult(200, 200, 0), US, unsettled = true),
        )
        // Photos being settled keep the result, so the words are said whatever this tap did (the engine's counts add up to the total).
        assertEquals("Nothing was put back. Some photos are still being settled.", FreeUpText.putBackDone(PutBackResult(0, 0, 0), US, unsettled = true))
        assertEquals(
            "Nothing was put back.\n8 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on your backup drive, as last checked. " +
                "Some photos are still being settled.",
            FreeUpText.putBackDone(PutBackResult(0, 8, 0, gone = 8), US, unsettled = true),
        )
        // The same answer again: no invitation to tap, still the journal's words.
        assertEquals(
            "200 items are out of Trash. Some photos are still being settled.",
            FreeUpText.putBackDone(PutBackResult(200, 200, 0), US, unsettled = true, stalled = true),
        )
        assertEquals("1 item is out of Trash.", FreeUpText.putBackDone(PutBackResult(1, 1, 0), US, stalled = true))
        // A tap that put nothing back says what to do while it waits.
        assertEquals(
            "Nothing was put back. Some photos are still being settled. Open Free up space again in a few minutes.",
            FreeUpText.putBackDone(PutBackResult(0, 0, 0), US, unsettled = true, waits = true),
        )
        assertEquals(
            "200 items are out of Trash. Some photos are still being settled. Open Free up space again in a few minutes.",
            FreeUpText.putBackDone(PutBackResult(200, 200, 0), US, unsettled = true, stalled = true, waits = true),
        )
        // Nothing came back but some are still in Trash: the result stays, and the journal is said.
        assertEquals(
            "Nothing was put back yet.\n3 items are still in Trash. Tap Put them back to try again. Some photos are still being settled.",
            FreeUpText.putBackDone(PutBackResult(0, 3, 3), US, unsettled = true),
        )
        assertEquals(
            "Put back 100 of 300 items.\n200 are still in Trash. Tap Put them back again for them. Some photos are still being settled.",
            FreeUpText.putBackDone(PutBackResult(100, 300, 200), US, unsettled = true),
        )
        assertEquals("Free up space is busy. Try again in a moment.", FreeUpText.putBackDone(PutBackResult(0, 0, 0, busy = true), US, unsettled = true))
        assertEquals("Put back 200 items.", FreeUpText.putBackDone(PutBackResult(200, 200, 0), US))
        // The same answer twice running: no way to put them back again, and where they are instead.
        assertEquals(
            "Nothing was put back.\n3 items are still in Trash. Restore in Trash puts them back.",
            FreeUpText.putBackDone(PutBackResult(0, 3, 3), US, stalled = true),
        )
        assertEquals(
            "Nothing was put back.\n1 item is still in Trash. Restore in Trash puts it back.",
            FreeUpText.putBackDone(PutBackResult(0, 1, 1), US, stalled = true),
        )
        assertEquals(
            "Nothing was put back.\n3 items are still in Trash. Restore in Trash puts them back. Some photos are still being settled.",
            FreeUpText.putBackDone(PutBackResult(0, 3, 3), US, unsettled = true, stalled = true),
        )
        assertFalse(FreeUpText.putBackDone(PutBackResult(0, 3, 3), US, stalled = true).contains("Tap Put them back"))
        assertEquals(
            "Left alone: 1 was already in Trash or is no longer on this phone.",
            FreeUpText.leftLines(MoveResult(MoveEnd.DONE, alreadyInTrash = 1), drive, US).single(),
        )
    }

    @Test
    fun everyWayAMoveEndsHasItsLine() {
        val base = MoveResult(MoveEnd.DONE, moved = 0, notMoved = 200)
        val until = 1_800_000_000_000L
        fun line(end: MoveEnd, r: MoveResult = base) = FreeUpText.moveEnded(r.copy(end = end), drive, until, UTC, US)
        assertNull(line(MoveEnd.DONE, MoveResult(MoveEnd.DONE, moved = 200)))
        // Every batch was asked and some were left (more than Android takes at once): said, never left as if all had moved.
        assertEquals(
            "2,000 moved to Trash. 500 items stay on this phone, checked until 15 Jan, 8:00 AM, not moved yet.",
            line(MoveEnd.DONE, MoveResult(MoveEnd.DONE, moved = 2_000, notMoved = 500)),
        )
        // What an earlier request of ours put in Trash has its own line: the count here is this move's, never a sum.
        assertEquals(
            "2,000 moved to Trash. 500 items stay on this phone, checked until 15 Jan, 8:00 AM, not moved yet.",
            line(MoveEnd.DONE, MoveResult(MoveEnd.DONE, moved = 2_000, notMoved = 500, landedEarlier = 5)),
        )
        assertEquals("200 items stay on this phone, checked until 15 Jan, 8:00 AM.", line(MoveEnd.DECLINED))
        assertEquals("The next batch was not allowed. 200 items stay on this phone, checked until 15 Jan, 8:00 AM.", line(MoveEnd.DECLINED, base.copy(moved = 400)))
        assertEquals(
            "Stopped: 4,000 moved to Trash. 5,790 items stay on this phone, checked until 15 Jan, 8:00 AM, not moved yet.",
            line(MoveEnd.STOPPED, MoveResult(MoveEnd.STOPPED, moved = 4_000, notMoved = 5_790)),
        )
        assertEquals("Android's confirmation could not be shown. Try again.", line(MoveEnd.COULD_NOT_ASK))
        assertEquals("Android has not answered yet. Open Free up space again in a few minutes.", line(MoveEnd.NO_ANSWER))
        assertEquals("Plug in Backup SSD. Each copy is looked at once more before its photo moves.", line(MoveEnd.DESTINATION_GONE))
        assertEquals("The backup destination changed. Check again.", line(MoveEnd.DESTINATION_CHANGED))
        assertEquals(FreeUpText.LOCATION_FIRST, line(MoveEnd.LOCATION_ACCESS_LOST))
        assertEquals("The move stopped: Free up space could not save its record. The photos not moved stay on this phone. Free some room, then move again.", line(MoveEnd.NO_ROOM))
        assertEquals("Nothing checked is waiting. Check the copies first.", line(MoveEnd.NOTHING_TO_MOVE))
        assertTrue(line(MoveEnd.BUSY).orEmpty().contains("maybe in another window"))
        for (end in MoveEnd.entries) if (end != MoveEnd.DONE) assertTrue("$end", line(end) != null)
    }

    @Test
    fun theWarningForChangedPhotosSaysWhatIsTrueAndWhatToDo() {
        assertEquals(
            "1 photo changed after its copy was checked, so it has no checked copy. It is on this phone, or in Trash if it could not be put back. " +
                "Free up space asks to put it back the next time ${AppInfo.NAME} opens, if it is in Trash. To do it now, Restore it in Trash.",
            FreeUpText.changedAfterCheck(1, US),
        )
        assertEquals(
            "18 photos changed after their copies were checked, so they have no checked copy. They are on this phone, or in Trash if they could not be put back. " +
                "Free up space asks to put the ones in Trash back the next time ${AppInfo.NAME} opens. To do it now, Restore them in Trash.",
            FreeUpText.changedAfterCheck(18, US),
        )
        assertEquals("1,200 photos changed", FreeUpText.changedAfterCheck(1_200, US).substringBefore(" after"))
    }

    @Test
    fun whatWasLeftAloneIsCountedInPlainWords() {
        val r = MoveResult(MoveEnd.DONE, moved = 10, changed = 18, inUse = 2, copyMissing = 3, alreadyInTrash = 3, putBack = 1, waiting = 4, notOffered = 5, landedEarlier = 6)
        assertEquals(
            listOf(
                "5 are not offered any more, so they were not moved: since the check they were put in an album, tagged, given a date, changed, deleted or put in Trash, or the choices are not the same.",
                "2 are in use by another change and stay on this phone.",
                "3 did not match their copy on Backup SSD at the last look and stay on this phone.",
                "Left alone: 3 were already in Trash or are no longer on this phone.",
                "1 changed while it was moved and was put back.",
                "6 more are in Trash too, from an earlier request that Android answered late.",
                "4 are waiting for Android. If its dialog is open, answer it. They are on this phone or in Trash.",
            ),
            FreeUpText.leftLines(r, drive, US),
        )
        assertEquals(emptyList<String>(), FreeUpText.leftLines(MoveResult(MoveEnd.DONE, moved = 10), drive, US))
        assertEquals("1 is not offered any more, so it was not moved: since the check it was put in an album, tagged, given a date, changed, deleted or put in Trash, or the choices are not the same.", FreeUpText.leftLines(MoveResult(MoveEnd.DONE, notOffered = 1), drive, US).single())
        assertEquals("1 more is in Trash too, from an earlier request that Android answered late.", FreeUpText.leftLines(MoveResult(MoveEnd.DONE, landedEarlier = 1), drive, US).single())
    }

    @Test
    fun theCardSaysWhatIsGoingOnInTheOrderThatMatters() {
        assertEquals("Checking copies: 1,204 of 9,812", FreeUpText.cardStatus(1_204 to 9_812, 41_000_000_000L, 5_000_000_000L, 9_000_000_000L, drive, US))
        assertEquals("41.0 GB checked. Open to finish", FreeUpText.cardStatus(null, 41_000_000_000L, 5_000_000_000L, 9_000_000_000L, drive, US))
        assertEquals("5.0 GB of photos in Trash. Delete those photos in Trash to free the space", FreeUpText.cardStatus(null, 0, 5_000_000_000L, 9_000_000_000L, drive, US))
        assertEquals("About 9.0 GB is backed up on Backup SSD. Check the copies to free it.", FreeUpText.cardStatus(null, 0, 0, 9_000_000_000L, drive, US))
        assertNull(FreeUpText.cardStatus(null, 0, 0, 0, drive, US))
    }

    @Test
    fun theFreedUpTextSaysTheOnlyCopyAndHowToGetOneBack() {
        assertEquals("9,790 items, 41.0 GB, left this phone.", FreeUpText.freedHeadline(9_790, 41_000_000_000L, US))
        assertEquals("Their only copy is the one on Backup SSD. Keep it safe.", FreeUpText.freedOnlyCopy(drive))
        // A past check, with its day; never a promise that the copy is there now.
        val day1 = 1_799_000_000_000L
        val day2 = 1_800_000_000_000L
        assertEquals("Their only copy is the one on Backup SSD, checked on 3 Jan 2027. Keep it safe.", FreeUpText.freedOnlyCopy(drive, day1..day1, UTC, US))
        assertEquals("Their only copy is the one on Backup SSD, checked between 3 Jan 2027 and 15 Jan 2027. Keep it safe.", FreeUpText.freedOnlyCopy(drive, day1..day2, UTC, US))
        assertEquals("This phone now has 63.0 GB free.", FreeUpText.phoneFree(63_000_000_000L, US))
        val how = FreeUpText.freedHowToGetBack(drive)
        // Freed up has no "Put them back" button (that is the Result page's): the way back it names is Restore in Trash.
        assertTrue(how, !how.contains("Put them back") && how.contains("Restore in Trash") && how.contains("Copy to phone") && how.contains("copied back from $drive"))
        assertEquals("January 2027", FreeUpText.month(1_800_000_000_000L, UTC, US))
        // The month as a title on its own (nominative), not inside a date: some languages spell the two differently.
        assertEquals("январь 2027", FreeUpText.month(1_800_000_000_000L, UTC, java.util.Locale.forLanguageTag("ru")))
        assertEquals("120 items, 1.2 GB", FreeUpText.monthLine(120, 1_200_000_000L, US))
    }

    @Test
    fun aPauseSaysWhatToDoWhenItWillNotPassByItself() {
        assertEquals("Paused: phone is warm. It will go on by itself.", FreeUpText.pausedLine(ScanCondition.Paused(Reason.THERMAL)))
        assertEquals("Paused: battery saver is on. Turn off battery saver to go on now.", FreeUpText.pausedLine(ScanCondition.Paused(Reason.BATTERY_SAVER)))
        assertEquals("Paused: battery is low. Charge the phone to go on now.", FreeUpText.pausedLine(ScanCondition.Paused(Reason.LOW_BATTERY)))
        assertNull(FreeUpText.pausedLine(ScanCondition.Idle))
    }

    @Test
    fun checkingAndMovingSayHowFarTheyAre() {
        assertEquals("Checking 1,204 of 9,812 copies", FreeUpText.checking(1_204, 9_812, US))
        assertEquals("Getting ready", FreeUpText.checking(0, 0, US))
        assertEquals("6.1 GB of 41.2 GB", FreeUpText.checkBytes(6_100_000_000L, 41_200_000_000L, US))
        assertNull(FreeUpText.checkBytes(0, 0, US))
        assertEquals("Moving 2,000 of 9,790 to Trash", FreeUpText.moving(2_000, 9_790, US))
    }

    // ---- Round 2 of the review ----

    @Test
    fun theWordsAgreeWithTheirCountWhenItIsOne() {
        val one = FreeUpText.kept(KeptReason.NOT_BACKED_UP_AS_NOW, 1, drive, 30, US)
        assertEquals("1 not backed up as it is now", one)
        assertEquals("1 kept because the photo it goes with stays", FreeUpText.kept(KeptReason.PARTNER_KEPT, 1, drive, 30, US))
        assertEquals("3 kept because the photo they go with stays", FreeUpText.kept(KeptReason.PARTNER_KEPT, 3, drive, 30, US))
        val lines = FreeUpText.leftLines(MoveResult(MoveEnd.DONE, changed = 1, inUse = 1, copyMissing = 1, notOffered = 1), drive, US)
        assertEquals(
            listOf(
                "1 is not offered any more, so it was not moved: since the check it was put in an album, tagged, given a date, changed, deleted or put in Trash, or the choices are not the same.",
                "1 is in use by another change and stays on this phone.",
                "1 did not match its copy on $drive at the last look and stays on this phone.",
            ),
            lines,
        )
        val many = FreeUpText.leftLines(MoveResult(MoveEnd.DONE, changed = 2, inUse = 2, copyMissing = 2), drive, US)
        assertEquals("2 are in use by another change and stay on this phone.", many[0])
        assertEquals("2 did not match their copy on $drive at the last look and stay on this phone.", many[1])
        assertEquals("1 item stays on this phone.", FreeUpText.moveEnded(MoveResult(MoveEnd.DECLINED, notMoved = 1), drive, 0, UTC, US))
    }

    @Test
    fun aStoppedMoveSaysWhatMovedAndTheLateLandingIsSaidByItsOwnLine() {
        val r = MoveResult(MoveEnd.STOPPED, moved = 3, landedEarlier = 2, notMoved = 5)
        // The headline says "Moved 3": the line under it says 3 too, and the 2 that an earlier request moved have their own line.
        assertEquals("Stopped: 3 moved to Trash. 5 items stay on this phone, not moved yet.", FreeUpText.moveEnded(r, drive, 0, UTC, US))
        assertEquals("2 more are in Trash too, from an earlier request that Android answered late.", FreeUpText.leftLines(r, drive, US).single())
        // Nothing left over: no claim about the rest.
        assertEquals("Stopped: 3 moved to Trash.", FreeUpText.moveEnded(r.copy(notMoved = 0), drive, 0, UTC, US))
    }

    @Test
    fun theConfirmSaysWhatTheCheckIncludedAndNothingMoreThanItKnows() {
        val none = FreeUpOptions()
        assertFalse(FreeUpText.moveBody(drive, none).contains("includes"))
        assertTrue(FreeUpText.moveBody(drive, none.copy(includeFavourites = true)).contains("This includes favourites."))
        assertTrue(FreeUpText.moveBody(drive, none.copy(includePrivate = true)).contains("This includes photos in private folders."))
        assertTrue(FreeUpText.moveBody(drive, none.copy(includeFavourites = true, includePrivate = true)).contains("This includes favourites and photos in private folders."))
        assertTrue(FreeUpText.moveBody(drive, null).contains("Favourites and photos in private folders are moved too if you chose to check them."))
    }

    @Test
    fun theThreeCountsOfAPutBackAreALineEachAndTheOnlyCopyOfADeletedOneIsAPastCheck() {
        val said = FreeUpText.putBackDone(PutBackResult(100, 300, 150, gone = 50), US, drive = drive)
        assertEquals(
            listOf(
                "Put back 100 of 300 items.",
                "50 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on Backup SSD, as last checked.",
                "150 are still in Trash. Tap Put them back again for them.",
            ),
            said.split("\n"),
        )
        assertEquals(
            "Put back 4 of 5 items.\n1 could not be put back: it was deleted from Trash, or put there again later. If it was deleted, its only copy is on Backup SSD, as last checked.",
            FreeUpText.putBackDone(PutBackResult(4, 5, 0, gone = 1), US, drive = drive),
        )
        // What is being settled follows the last count on its own line's end.
        assertEquals(
            listOf("Put back 4 of 5 items.", "1 is still in Trash. Tap Put them back again for it. Some photos are still being settled."),
            FreeUpText.putBackDone(PutBackResult(4, 5, 1), US, unsettled = true).split("\n"),
        )
        // The copy is a past check, never "is there now": the drive is not looked at here. No name known: the words the page uses.
        assertTrue(said, !said.contains(" now"))
        assertTrue(FreeUpText.putBackDone(PutBackResult(0, 2, 0, gone = 2), US).contains("only copy on your backup drive, as last checked."))
    }

    @Test
    fun aPutBackSaysHowManyOfHowManyAndNeverAll() {
        assertEquals("Put back 5 items.", FreeUpText.putBackDone(PutBackResult(5, 5, 0), US))
        assertEquals("Put back 1 item.", FreeUpText.putBackDone(PutBackResult(1, 1, 0), US))
        // Some are still in Trash (a request was declined, or Android takes 200 a time): said so, with the way to the rest.
        assertEquals("Put back 200 of 500 items.\n300 are still in Trash. Tap Put them back again for them.", FreeUpText.putBackDone(PutBackResult(200, 500, 300), US))
        assertEquals("Put back 4 of 5 items.\n1 is still in Trash. Tap Put them back again for it.", FreeUpText.putBackDone(PutBackResult(4, 5, 1), US))
        // Gone only: said with the engine's own words (an item can be still in Trash, but changed, or put there again with a new date: never "gone" alone), and nothing is said to be in Trash or put back again.
        assertEquals("Put back 5 of 8 items.\n3 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on your backup drive, as last checked.", FreeUpText.putBackDone(PutBackResult(5, 8, 0, gone = 3), US))
        assertEquals("Put back 7 of 8 items.\n1 could not be put back: it was deleted from Trash, or put there again later. If it was deleted, its only copy is on your backup drive, as last checked.", FreeUpText.putBackDone(PutBackResult(7, 8, 0, gone = 1), US))
        assertEquals("Nothing was put back.\n8 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on your backup drive, as last checked.", FreeUpText.putBackDone(PutBackResult(0, 8, 0, gone = 8), US))
        // Gone and still in Trash: both counts, and only the ones still in Trash get the way to put them back.
        assertEquals(
            "Nothing was put back yet.\n3 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on your backup drive, as last checked.\n5 items are still in Trash. Tap Put them back to try again.",
            FreeUpText.putBackDone(PutBackResult(0, 8, 5, gone = 3), US),
        )
        // All three: what came back, what was gone, what is still in Trash. They add up to the total the engine asked for.
        assertEquals(
            "Put back 200 of 500 items.\n50 could not be put back: they were deleted from Trash, or put there again later. A deleted one has its only copy on your backup drive, as last checked.\n250 are still in Trash. Tap Put them back again for them.",
            FreeUpText.putBackDone(PutBackResult(200, 500, 250, gone = 50), US),
        )
        assertEquals(
            "Put back 4 of 6 items.\n1 could not be put back: it was deleted from Trash, or put there again later. If it was deleted, its only copy is on your backup drive, as last checked.\n1 is still in Trash. Tap Put them back again for it.",
            FreeUpText.putBackDone(PutBackResult(4, 6, 1, gone = 1), US),
        )
        // Busy says only that: no count is claimed from a result that asked nothing.
        assertEquals("Free up space is busy. Try again in a moment.", FreeUpText.putBackDone(PutBackResult(0, 0, 0, busy = true, gone = 2), US))
        assertEquals("Nothing was put back yet.\n500 items are still in Trash. Tap Put them back to try again.", FreeUpText.putBackDone(PutBackResult(0, 500, 500), US))
        assertEquals("Nothing was put back yet.\n1 item is still in Trash. Tap Put them back to try again.", FreeUpText.putBackDone(PutBackResult(0, 1, 1), US))
        assertEquals("Nothing was put back.", FreeUpText.putBackDone(PutBackResult(0, 0, 0), US))
        assertEquals("Free up space is busy. Try again in a moment.", FreeUpText.putBackDone(PutBackResult(0, 0, 0, busy = true), US))
    }

    @Test
    fun theFreedRowsSayWhenTheGoneWasNoticedNotWhenTrashWasEmptied() {
        assertEquals("2.0 MB, left Trash by 15 Jan", FreeUpText.freedRow(2_000_000, 1_800_000_000_000L, UTC, US))
    }

    @Test
    fun theCheckBeforeMovingIsSaidAsWhatToDo() {
        assertTrue(FreeUpText.checkedUntil(1_800_000_000_000L, UTC, US).endsWith("After that, check them again before moving."))
        assertTrue(FreeUpText.CHECK_NOTE.startsWith("Checking moves nothing."))
        assertTrue(FreeUpText.mediaManagement(ManageStatus.NOT_ALLOWED, 9_790, US)!!.contains("about 49 times in all"))
    }
}

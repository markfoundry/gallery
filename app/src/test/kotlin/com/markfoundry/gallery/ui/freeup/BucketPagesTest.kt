package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpCounts
import com.markfoundry.gallery.freeup.FreeUpDestination
import com.markfoundry.gallery.freeup.FreeUpMover
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.freeup.KeptReason
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.RefusedBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pages of Free up space with a bucket as destination, in the words of sealed-bucket/spec/CLOUD_DELETE.md 13.2 (UK English, no dashes). */
class BucketPagesTest {
    private val bucket = FreeUpDestination(target = "cloud:s3.example.invalid/photos/", stamp = "repo:" + "ab".repeat(32), treeUri = "", name = "Holiday bucket", volumeId = "")

    private fun ui(
        offer: com.markfoundry.gallery.freeup.FreeUpOffer? = anOffer(count = 1_240, bytes = 18_200_000_000L).copy(destination = bucket),
        refusal: FreeUpRefusal? = null,
        summary: com.markfoundry.gallery.freeup.FreeUpSummary = aSummary().copy(destination = bucket),
    ) = loaded(offer = offer, refusal = refusal, summary = summary).copy(bucket = true, driveName = bucket.name)

    private fun page(u: FreeUpUi) = FreeUpPages.of(u, US, UTC)

    private fun FreeUpPage.texts() = blocks.filterIsInstance<FreeUpBlock.Text>().map { it.text }

    private fun FreeUpPage.actions() = blocks.flatMap { b ->
        when (b) {
            is FreeUpBlock.Buttons -> listOfNotNull(b.primary) + b.secondary
            is FreeUpBlock.Note -> b.actions
            else -> emptyList()
        }
    }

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
    } + listOfNotNull(confirm?.title, confirm?.text)

    @Test
    fun chooseSaysWhatItDoesHowMuchCanBeCheckedAndHasTheOneButton() {
        val p = page(ui())
        assertEquals(FreeUpStep.CHOOSE, p.step)
        assertTrue(p.texts().contains("Removes photos and videos from this phone that are safely in your cloud. They stay in your backup."))
        val h = p.blocks.filterIsInstance<FreeUpBlock.Headline>().single()
        assertEquals("1,240 items, 18.2 GB can be checked", h.sub)
        val check = p.actions().single { it.action == FreeUpAction.CHECK }
        assertEquals("Check with your cloud", check.label)
        assertTrue(p.texts().contains("Uses Wi-Fi only, never mobile data. If Wi-Fi drops while a copy is read back, the check stops and that copy is not counted as checked. Nothing is removed in this step."))
        assertTrue(p.blocks.contains(FreeUpBlock.Choices))
        // The drive's lines about the only copy and a memory card are not a bucket's.
        assertTrue(p.everyText().none { it.contains("memory card") || it.contains("only copy") })
        val stays = p.blocks.filterIsInstance<FreeUpBlock.Stays>().single().rows
        assertEquals(listOf("Newer than 30 days: 1,340", "Favourite: 212"), stays)
    }

    @Test
    fun theKeptReasonsAtChooseAreThoseOf13_2() {
        val words = mapOf(
            KeptReason.NOT_BACKED_UP_AS_NOW to "Not backed up yet",
            KeptReason.CHANGED_SINCE_BACKUP to "Changed since it was backed up",
            KeptReason.RECENT to "Newer than 30 days",
            KeptReason.FAVOURITE to "Favourite",
            KeptReason.PRIVATE_FOLDER to "In a private folder",
            KeptReason.ID_DATA to "In an album, tagged or dated in ${AppInfo.NAME}",
        )
        for ((r, w) in words) assertEquals(w, BucketText.keptReason(r, 30))
        assertEquals("The copy in the cloud is not the same file", BucketText.why(FreeUpWhy.COPY_DIFFERENT))
        assertEquals("Could not be checked with your cloud", BucketText.why(FreeUpWhy.COPY_NOT_CHECKED))
        assertEquals("Its backup copy cannot be checked yet", BucketText.why(FreeUpWhy.NO_CHECKSUM))
        // A file the ledger counts as backed up is never "not backed up yet": its copy is what is not there.
        assertEquals("Not found in your cloud", BucketText.why(FreeUpWhy.COPY_MISSING))
        assertEquals("Deleted from backup", BucketText.DELETED)
    }

    @Test
    fun nothingToFreeHasTheEmptyWords() {
        val p = page(ui(offer = anOffer(count = 0, bytes = 0).copy(destination = bucket)))
        assertTrue(p.texts().contains("Nothing to free up. Every item on this phone is newer than 30 days, not backed up yet, or kept by your choices."))
        assertTrue(p.actions().none { it.action == FreeUpAction.CHECK })
    }

    @Test
    fun theCheckSaysHowFarWithTheBucket() {
        val p = page(ui().copy(check = checking(done = 212, total = 1_240)))
        assertEquals("Checking 212 of 1,240 with your cloud", p.blocks.filterIsInstance<FreeUpBlock.Progress>().single().line)
        assertEquals(FreeUpAction.STOP_CHECK, p.actions().single().action)
    }

    @Test
    fun theResultIsOneSentenceWithKeptRowsTheRecoveryCodeAndMove() {
        val s = aSummary(verified = 1_198, verifiedBytes = 17_600_000_000L, noMatch = mapOf(FreeUpWhy.COPY_DIFFERENT to 30, FreeUpWhy.NO_CHECKSUM to 12)).copy(destination = bucket)
        val p = page(ui(summary = s))
        assertEquals(FreeUpStep.READY, p.step)
        val h = p.blocks.filterIsInstance<FreeUpBlock.Headline>().single()
        // The two numbers are one sentence, so a screen reader says them together.
        assertEquals("1,198 items (17.6 GB) are verified in your cloud.", h.big)
        assertEquals(null, h.sub)
        val kept = p.blocks.filterIsInstance<FreeUpBlock.Kept>().single()
        assertEquals("42 kept", kept.title)
        assertEquals(listOf("The copy in the cloud is not the same file: 30", "Its backup copy cannot be checked yet: 12"), kept.rows.map { it.label })
        assertEquals(listOf("freeup-kept-copy-different-btn", "freeup-kept-no-checksum-btn"), kept.rows.map { it.tag })
        assertTrue(p.texts().contains("To see them on a new phone you need your recovery code."))
        assertEquals("Move 1,198 to Trash", p.actions().single { it.action == FreeUpAction.MOVE }.label)
        // Back up again is not a bucket's: the same name would be found again.
        assertTrue(p.actions().none { it.action == FreeUpAction.BACK_UP_AGAIN })
        val confirm = page(ui(summary = s).copy(confirming = true)).confirm!!
        assertEquals("Move 1,198 items to Trash?", confirm.title)
        assertTrue(confirm.text.contains("They stay in your backup."))
    }

    @Test
    fun doneSaysTrashEmptiesAfterThirtyDaysAndPutThemBackStays() {
        val moved = MoveResult(MoveEnd.DONE, moved = 1_198, movedBytes = 17_600_000_000L, trashEndsSec = 1_800_000_000L, batch = "m1")
        val s = aSummary(inTrash = 1_198, inTrashBytes = 17_600_000_000L, trashEndsSec = 1_800_000_000L).copy(destination = bucket)
        val p = page(ui(summary = s).copy(result = moved, resultInTrash = 1_198))
        assertEquals(FreeUpStep.RESULT, p.step)
        assertTrue(p.texts().contains("Moved to Trash. Android empties Trash after 30 days. To get the space now, delete them in Trash."))
        assertTrue(p.actions().any { it.action == FreeUpAction.PUT_BACK })
    }

    @Test
    fun oneGoneAfterTheMoveIsOfferedBackOnEveryPageUntilItIs() {
        val moved = MoveResult(MoveEnd.DONE, moved = 3, movedBytes = 3, trashEndsSec = 1_800_000_000L, batch = "m1", copyGone = 1, goneBatch = "m1/gone")
        val s = aSummary(inTrash = 3, inTrashBytes = 3, trashEndsSec = 1_800_000_000L).copy(destination = bucket, copyGone = 1, goneBatches = listOf("m1/gone"))
        val result = page(ui(summary = s).copy(result = moved, resultInTrash = 3))
        val note = result.blocks.filterIsInstance<FreeUpBlock.Note>().single { it.text.startsWith("1 of these") }
        assertEquals(com.markfoundry.gallery.ui.freeup.NoteTone.WARNING, note.tone)
        // While they stand the page does not invite emptying Trash.
        assertTrue(result.everyText().none { it.contains("delete them in Trash") || it.contains("delete those photos in Trash") })
        val back = result.actions().single { it.action == FreeUpAction.PUT_BACK_GONE }
        assertEquals("Put it back", back.label)
        assertEquals("freeup-put-back-gone-btn", back.action.tag)
        // After Done, and after a restart: Choose says it too, with the same button.
        val choose = page(ui(summary = s))
        assertTrue(choose.actions().any { it.action == FreeUpAction.PUT_BACK_GONE })
        // With no move's list above it, never "of these".
        assertTrue(choose.everyText().any { it == "1 photo in Trash has no copy in your cloud as it was checked: the copy is gone, or changed since. Put it back on this phone." })
        assertTrue(choose.everyText().none { it.startsWith("1 of these") })
        assertTrue(choose.everyText().none { it.contains("delete those photos in Trash") })
        // Nothing gone: nothing said.
        assertTrue(page(ui()).actions().none { it.action == FreeUpAction.PUT_BACK_GONE })
        // The backup switched to a drive since, or has no destination now: still said, with its button, and still no invitation to delete;
        // as the bucket it was backed up to (the summary counts it as one the backup no longer uses), never "your bucket".
        val drive = FreeUpDestination(target = "saf:tree", stamp = "vol:1", treeUri = "tree", name = "Stick", volumeId = "1")
        val since = s.copy(goneElsewhere = 1)
        for (u in listOf(ui(summary = since.copy(destination = drive)).copy(bucket = false, driveName = "Stick"), ui(summary = since.copy(destination = null), refusal = FreeUpRefusal.NO_DESTINATION).copy(bucket = false))) {
            val other = page(u)
            assertTrue(other.step.toString(), other.actions().any { it.action == FreeUpAction.PUT_BACK_GONE })
            assertTrue(other.everyText().any { it == "1 photo in Trash has no copy in the cloud it was backed up to as it was checked: the copy is gone, or changed since. Put it back on this phone." })
            // The general line of a page with no destination ("a checked copy on a drive or in your cloud") is about no photo of these.
            assertTrue(other.everyText().none { it.contains("your cloud") && "on a drive or in your cloud" !in it })
            assertTrue(other.everyText().none { it.contains("delete those photos in Trash") })
        }
        // Under a move's result, with an old bucket's among them.
        val mixed = page(ui(summary = s.copy(copyGone = 2, goneElsewhere = 1)).copy(result = moved, resultInTrash = 3))
        assertTrue(mixed.everyText().any { it == "2 of these have no copy in the cloud they were backed up to as they were checked: the copies are gone, or changed since. Put them back on this phone." })
    }

    @Test
    fun photosMaybeMovedAfterTheyChangedAreSaidOnTheBucketsPagesOnceAndNoDeleteIsInvited() {
        val line = "1 photo may have been moved to Trash by Free up space or another app after it changed. Check Trash; it stays there for up to 30 days."
        // Ready, with its own way to Trash (nothing else of Free up space's is there).
        val ready = page(ui(summary = aSummary(verified = 5, verifiedBytes = 5).copy(destination = bucket, changedThenTrashed = 1)))
        val note = ready.blocks.filterIsInstance<FreeUpBlock.Note>().single { it.text == line }
        assertEquals(com.markfoundry.gallery.ui.freeup.NoteTone.WARNING, note.tone)
        assertEquals(listOf(FreeUpAction.OPEN_TRASH), note.actions.map { it.action })
        // Under a move's result: once, and no word of deleting in Trash.
        val moved = MoveResult(MoveEnd.DONE, moved = 3, movedBytes = 3, trashEndsSec = 1_800_000_000L, batch = "m1", changedThenTrashed = 1)
        val s = aSummary(inTrash = 3, inTrashBytes = 3, trashEndsSec = 1_800_000_000L).copy(destination = bucket, changedThenTrashed = 1)
        val done = page(ui(summary = s).copy(result = moved, resultInTrash = 3))
        assertEquals(1, done.everyText().count { it == line })
        assertTrue(done.everyText().none { it.contains("delete them in Trash") })
    }

    @Test
    fun aLookAfterTheMoveThatCouldNotBeMadeIsSaidOnTheDonePageWithNoInvitationToDelete() {
        val moved = MoveResult(MoveEnd.DONE, moved = 3, movedBytes = 3, trashEndsSec = 1_800_000_000L, batch = "m1", notLookedAfter = 3)
        val s = aSummary(inTrash = 3, inTrashBytes = 3, trashEndsSec = 1_800_000_000L).copy(destination = bucket, notLookedAfter = 3)
        val done = page(ui(summary = s).copy(result = moved, resultInTrash = 3))
        val note = done.blocks.filterIsInstance<FreeUpBlock.Note>().single { it.text.startsWith("3 photos in Trash could not be looked at") }
        assertEquals(
            "3 photos in Trash could not be looked at in your cloud after their move, so whether their copies are still there is not known. " +
                "Look again on Wi-Fi, or put them back on this phone.",
            note.text,
        )
        assertEquals(com.markfoundry.gallery.ui.freeup.NoteTone.WARNING, note.tone)
        // Its own way to look, which needs nothing left to check (Choose has no Check button then).
        val (look, back) = note.actions
        assertEquals(2, note.actions.size)
        // And the way out of Trash when no look can vouch for them (the list damaged, another key): on every page, after a restart too.
        assertEquals(FreeUpAction.PUT_BACK_UNLOOKED, back.action)
        assertEquals("Put them back", back.label)
        assertEquals("freeup-put-back-unlooked-btn", back.action.tag)
        assertTrue(back.enabled)
        assertTrue(page(ui(summary = s)).actions().any { it.action == FreeUpAction.PUT_BACK_UNLOOKED })
        assertEquals(FreeUpAction.LOOK_AGAIN, look.action)
        assertEquals("Look again", look.label)
        assertEquals("freeup-look-again-btn", look.action.tag)
        assertTrue(look.enabled)
        // While a check runs the page is the check's, with no Look again (the controller refuses one too).
        val checking = page(ui(summary = s).copy(check = com.markfoundry.gallery.freeup.FreeUpCheckState(running = true)))
        assertTrue(checking.actions().none { it.action == FreeUpAction.LOOK_AGAIN })
        val nothingLeft = page(ui(summary = s, offer = anOffer(count = 0, bytes = 0).copy(destination = bucket)))
        assertTrue(nothingLeft.actions().none { it.action == FreeUpAction.CHECK })
        assertTrue(nothingLeft.actions().any { it.action == FreeUpAction.LOOK_AGAIN })
        assertTrue(done.everyText().none { it.contains("delete them in Trash") || it.contains("delete those photos in Trash") })
        assertTrue(done.actions().any { it.action == FreeUpAction.PUT_BACK })
        // After Done and after a restart, until a check has looked.
        val choose = page(ui(summary = s))
        assertTrue(choose.everyText().any { it.startsWith("3 photos in Trash could not be looked at") })
        assertTrue(choose.everyText().none { it.contains("delete those photos in Trash") })
        assertEquals("1 photo in Trash could not be looked at in your cloud after its move. Open to look again or put it back.", BucketText.cardStatus(null, 0, 5, 0, US, notLookedAfter = 1))
        assertEquals(BucketText.trashCardLine(0, 2, US), BucketText.cardStatus(null, 0, 5, 9, US, notLookedAfter = 2))
        assertEquals(null, BucketText.trashCardLine(0, 0, US))
    }

    @Test
    fun photosInTrashOfABucketTheBackupNoLongerUsesAreNeverSaidToBeInYourBucketOnTheCardOrThePages() {
        val drive = FreeUpDestination(target = "saf:tree", stamp = "vol:1", treeUri = "tree", name = "Stick", volumeId = "1")
        fun notes(s: com.markfoundry.gallery.freeup.FreeUpSummary) = page(ui(summary = s).copy(bucket = false, driveName = "Stick")).blocks.filterIsInstance<FreeUpBlock.Note>()
        // All not looked at, of an old bucket (a drive now): no look from here can help, so the words say put them back.
        val all = aSummary(inTrash = 3, inTrashBytes = 3).copy(destination = drive, notLookedAfter = 3, notLookedElsewhere = 3)
        val note = notes(all).single { it.text.startsWith("3 photos in Trash") }
        assertEquals(
            "3 photos in Trash could not be looked at in the cloud they were backed up to after their move, and your backup no longer uses that cloud or key, " +
                "so whether their copies are still there cannot be told from here. Put them back on this phone.",
            note.text,
        )
        assertTrue(note.actions.any { it.action == FreeUpAction.PUT_BACK_UNLOOKED })
        assertEquals(
            "1 photo in Trash could not be looked at in the cloud it was backed up to after its move, and your backup no longer uses that cloud or key, " +
                "so whether its copy is still there cannot be told from here. Put it back on this phone.",
            BucketText.notLookedAfter(1, US, elsewhere = 1),
        )
        // Some of them: Look again can still look at the rest.
        assertEquals(
            "3 photos in Trash could not be looked at in the cloud they were backed up to after their move, so whether their copies are still there is not known. " +
                "Look again on Wi-Fi, or put them back on this phone.",
            notes(all.copy(notLookedElsewhere = 1)).single { it.text.startsWith("3 photos in Trash") }.text,
        )
        // The card, for a drive's backup and a bucket's alike.
        assertEquals("1 photo in Trash has no copy in the cloud it was backed up to as it was checked. Open to put it back.", BucketText.trashCardLine(1, 0, US, goneElsewhere = 1))
        assertEquals("2 photos in Trash have no copy in the cloud they were backed up to as they were checked. Open to put them back.", BucketText.trashCardLine(2, 0, US, goneElsewhere = 1))
        assertEquals("1 photo in Trash could not be looked at in the cloud it was backed up to after its move. Open to put it back.", BucketText.trashCardLine(0, 1, US, notLookedElsewhere = 1))
        assertEquals(
            "3 photos in Trash could not be looked at in the cloud they were backed up to after their move. Open to look again or put them back.",
            BucketText.trashCardLine(0, 3, US, notLookedElsewhere = 1),
        )
        assertEquals(BucketText.trashCardLine(0, 3, US, notLookedElsewhere = 3), BucketText.trashCardLine(all, US))
        assertEquals(BucketText.trashCardLine(2, 0, US, goneElsewhere = 1), BucketText.trashCardLine(aSummary().copy(destination = drive, copyGone = 2, goneElsewhere = 1), US))
        assertEquals(BucketText.trashCardLine(1, 0, US, goneElsewhere = 1), BucketText.cardStatus(null, 0, 5, 0, US, copyGone = 1, goneElsewhere = 1))
        assertEquals(BucketText.trashCardLine(0, 2, US, notLookedElsewhere = 2), BucketText.cardStatus(null, 0, 5, 0, US, notLookedAfter = 2, notLookedElsewhere = 2))
    }

    @Test
    fun aMoveThatEndsAfterSomeBatchesNeverSaysNothingWasMovedAndAnExpiredCheckSaysCheckAgain() {
        assertEquals("Your cloud cannot be checked now, so nothing more was moved. Check again to see why.", BucketText.moveEnded(MoveResult(MoveEnd.DESTINATION_CHANGED, moved = 200)))
        assertEquals("Your cloud cannot be checked now, so nothing was moved. Check again to see why.", BucketText.moveEnded(MoveResult(MoveEnd.DESTINATION_CHANGED)))
        assertEquals("Your cloud could not be reached over Wi-Fi just now, so nothing more was moved.", BucketText.moveEnded(MoveResult(MoveEnd.DESTINATION_GONE, moved = 1)))
        assertEquals("Your cloud could not be reached over Wi-Fi just now, so nothing was moved.", BucketText.moveEnded(MoveResult(MoveEnd.DESTINATION_GONE)))
        val expired = MoveResult(MoveEnd.DONE, moved = 1, movedBytes = 1, batch = "m1", expired = 2)
        assertTrue(BucketText.leftLines(expired, US).contains("2 were checked more than a day before Android was asked, so they were not moved. Check them again."))
        assertTrue(FreeUpText.leftLines(expired.copy(expired = 1), "Stick", US).contains("1 was checked more than a day before Android was asked, so it was not moved. Check it again."))
        // Ready to move only after the confirm came up: not what it said, so they stay.
        val late = MoveResult(MoveEnd.DONE, moved = 1, movedBytes = 1, batch = "m1", notCounted = 2)
        assertTrue(BucketText.leftLines(late, US).contains("2 more became ready to move while you decided, so they were not moved and stay on this phone. Move to Trash again to move them."))
        assertTrue(FreeUpText.leftLines(late.copy(notCounted = 1), "Stick", US).contains("1 more became ready to move while you decided, so it was not moved and stays on this phone. Move to Trash again to move it."))
    }

    @Test
    fun eachRefusalIsAPlainPageWithOneActionInTheWordsOf13_2() {
        val words = mapOf(
            FreeUpRefusal.BACKUP_RUNNING to "A backup is running. Try again when it has finished.",
            FreeUpRefusal.BUCKET_OFFLINE to "Connect to Wi-Fi to check with your cloud",
            FreeUpRefusal.BUCKET_LIST_DAMAGED to "Free up space is paused: part of your backup's list cannot be read.",
        )
        for ((r, w) in words) {
            val p = page(ui(refusal = r))
            assertEquals(FreeUpStep.BLOCKED, p.step)
            val n = p.blocks.filterIsInstance<FreeUpBlock.Note>().first()
            assertEquals(w, n.text)
            assertEquals(1, n.actions.size)
        }
        for (r in FreeUpRefusal.entries.filter { it.isBucket }) {
            val n = page(ui(refusal = r)).blocks.filterIsInstance<FreeUpBlock.Note>().first()
            assertTrue(r.name, n.text.isNotBlank())
            assertEquals(r.name, 1, n.actions.size)
        }
        // Location access and photo access are said as for a drive.
        assertEquals(FreeUpText.LOCATION_FIRST, page(ui(refusal = FreeUpRefusal.LOCATION_ACCESS_OFF)).blocks.filterIsInstance<FreeUpBlock.Note>().first().text)
    }

    @Test
    fun aCheckThatLostTheNetworkOrTheBucketSaysSoAndCanGoOn() {
        val p = page(ui().copy(check = com.markfoundry.gallery.freeup.FreeUpCheckState(lastEnd = CheckEnd.DESTINATION_GONE)))
        val n = p.blocks.filterIsInstance<FreeUpBlock.Note>().single()
        assertTrue(n.text.startsWith("Stopped: the phone left Wi-Fi or your cloud did not answer."))
        assertEquals(FreeUpAction.GO_ON, n.actions.single().action)
    }

    @Test
    fun noWordOfABucketPageHasADashOrAnAmericanSpelling() {
        val s = aSummary(verified = 5, verifiedBytes = 5, noMatch = FreeUpWhy.entries.associateWith { 1 }, inTrash = 2, inTrashBytes = 2).copy(destination = bucket, copyGone = 2, goneBatches = listOf("m/gone"))
        val pages = listOf(
            page(ui(offer = anOffer(kept = KeptReason.entries.associateWith { 1 }).copy(destination = bucket))),
            page(ui(summary = s)),
            page(ui(summary = s).copy(confirming = true)),
            page(ui().copy(check = checking())),
        ) + FreeUpRefusal.entries.filter { it.isBucket }.map { page(ui(refusal = it)) }
        val all = pages.flatMap { it.everyText() } + FreeUpWhy.entries.map(BucketText::why) + KeptReason.entries.map { BucketText.keptReason(it, 30) }
        for (t in all) {
            assertFalse(t, t.contains('—') || t.contains('–') || t.contains(" - "))
            assertFalse(t, Regex("""(?i)\b(favorite|color|center|canceled)""").containsMatchIn(t))
        }
    }

    @Test
    fun lookAgainSaysWhatItFoundAndNeverVouchesForOneItCouldNotLookAt() {
        fun said(r: com.markfoundry.gallery.freeup.AfterLookCount) = BucketText.lookedAgain(com.markfoundry.gallery.freeup.LookAgain(r), US)
        assertEquals("Their copies are in your cloud.", said(com.markfoundry.gallery.freeup.AfterLookCount(there = 2)))
        assertEquals("Its copy is in your cloud.", said(com.markfoundry.gallery.freeup.AfterLookCount(there = 1)))
        assertEquals(
            "1 has no copy in your cloud as checked. 2 are in your cloud. 3 could still not be looked at. Look again later, on Wi-Fi. " +
                "1 was moved against a cloud or key your backup no longer uses, so it cannot be looked at. Put it back to keep it on this phone.",
            said(com.markfoundry.gallery.freeup.AfterLookCount(gone = 1, there = 2, pending = 3, elsewhere = 1)),
        )
        assertEquals(
            "2 were moved against a cloud or key your backup no longer uses, so they cannot be looked at. Put them back to keep them on this phone.",
            said(com.markfoundry.gallery.freeup.AfterLookCount(elsewhere = 2)),
        )
        assertEquals("Nothing is left to look at.", said(com.markfoundry.gallery.freeup.AfterLookCount()))
    }

    @Test
    fun lookAgainThatCouldNotLookSaysTheRealReasonAndPointsAtPutThemBackWhenNoLaterLookCanHelp() {
        fun why(refusal: FreeUpRefusal? = null, busy: Boolean = false, noRoom: Boolean = false) =
            BucketText.lookedAgain(com.markfoundry.gallery.freeup.LookAgain(refusal = refusal, busy = busy, noRoom = noRoom), US)
        // Waiting helps: said as what it is, never as the Wi-Fi when it is not.
        assertEquals("Free up space is busy with your cloud. Look again when it has finished.", why(busy = true))
        assertEquals("This phone has no room to save what the look found. Free some space, then look again.", why(noRoom = true))
        assertEquals("Your cloud could not be looked at now. Look again later, on Wi-Fi.", why(FreeUpRefusal.BUCKET_OFFLINE))
        assertEquals("Could not reach your cloud. Look again in a moment.", why(FreeUpRefusal.BUCKET_UNREACHABLE))
        // No later look can vouch for them: the bucket's own reason, and the way out.
        val wayOut = " Whether their copies are still there cannot be told now: put them back to keep them on this phone."
        assertEquals(BucketText.LIST_DAMAGED + wayOut, why(FreeUpRefusal.BUCKET_LIST_DAMAGED))
        assertEquals(BucketText.REPOSITORY_DAMAGED + wayOut, why(FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED))
        assertEquals(BucketText.CANNOT_USE + wayOut, why(FreeUpRefusal.CLOUD_DESTINATION))
        for (r in listOf(FreeUpRefusal.BUCKET_NEWER_FORMAT, FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_OTHER_BACKUP)) {
            val words = BucketText.refusal(r)!!
            assertEquals("$r", words + wayOut, why(r))
            assertFalse("$r", words.contains("Wi-Fi"))
        }
    }

    @Test
    fun freedUpSaysTheyAreInTheBucketAndHowToGetOneBackWithNoDriveToOpen() {
        val records = (1L..3L).map { record(it, target = bucket.target, stamp = bucket.stamp, verifiedAt = 1_799_000_000_000L).copy(lookedAfter = true) }
        val p = FreedList.page(records, bucket, bucket.name, UTC, US)
        val s = p.sections.single()
        assertEquals("In your cloud", s.title)
        assertTrue(s.onlyCopy.startsWith("They are in your cloud, verified on "))
        assertTrue(s.onlyCopy.endsWith("To see them on a new phone you need your recovery code."))
        assertTrue(s.howToGetBack.contains("Cloud library"))
        // An object's name says nothing to a person, and no drive opens it.
        assertTrue(s.months.flatMap { it.rows }.all { it.copy.isEmpty() && it.open == null })
        assertFalse(p.hasDrive)
        assertEquals(BucketText.FREED_WHAT_IS_LOST, p.whatIsLost)
        // A bucket or key the backup no longer uses (another key, a drive now, none): the bucket they were backed up to, with no way
        // through the Cloud library, whose bucket and key are the backup's now.
        for (now in listOf(bucket.copy(stamp = "repo:" + "cd".repeat(32)), com.markfoundry.gallery.freeup.FreeUpRules.destinationOf(com.markfoundry.gallery.domain.BackupConfig(treeUri = "content://tree", destName = "Stick")).first, null)) {
            val old = FreedList.page(records, now, now?.name.orEmpty(), UTC, US).sections.single()
            assertEquals("$now", BucketText.FREED_OTHER_SECTION, old.title)
            assertTrue(old.onlyCopy, old.onlyCopy.startsWith("They were verified in the cloud they were backed up to on "))
            assertTrue(old.onlyCopy.endsWith("Your backup no longer uses that cloud or key, so this phone cannot look at them."))
            assertFalse(old.onlyCopy.contains("your cloud") || old.onlyCopy.contains("They are in"))
            assertFalse(old.howToGetBack.contains("Cloud library"))
            assertFalse(old.current)
        }
        // With a drive's too, the Drives button is there and the drive's section is a drive's.
        val mixed = FreedList.page(records + record(9), bucket, bucket.name, UTC, US)
        assertTrue(mixed.hasDrive)
        assertTrue(mixed.sections.any { it.title.startsWith("On ") })
        // Emptied from Trash after their copy was not found in the bucket: a section of their own, never "in your bucket", no Restore.
        val gone = (4L..5L).map { record(it, target = bucket.target, stamp = bucket.stamp, verifiedAt = 1_799_000_000_000L).copy(batch = FreeUpMover.goneBatchOf("m1")) }
        val both = FreedList.page(records + gone, bucket, bucket.name, UTC, US)
        assertEquals(2, both.sections.size)
        val lost = both.sections.single { it.title == "Not in your cloud" }
        assertEquals("Their copies were not found in your cloud after they were moved to Trash, and they were then emptied from Trash.", lost.onlyCopy)
        assertEquals("They cannot be restored from your cloud or from this phone.", lost.howToGetBack)
        assertEquals(gone.map { it.name }.toSet(), lost.months.flatMap { it.rows }.map { it.name }.toSet())
        assertFalse(lost.onlyCopy.contains("are in your cloud") || lost.howToGetBack.contains("Cloud library"))
        assertEquals(3, both.sections.single { it.title == "In your cloud" }.months.sumOf { it.rows.size })
        // One whose copy could not be looked at after its move: a past check, never "they are in your bucket".
        val unlooked = FreedList.page(records + record(6, target = bucket.target, stamp = bucket.stamp, verifiedAt = 1_799_000_000_000L), bucket, bucket.name, UTC, US)
        val line = unlooked.sections.single().onlyCopy
        assertTrue(line, line.startsWith("They were verified in your cloud on ") && line.contains("The copy of 1 of them could not be looked at after its move."))
        assertFalse(line.contains("They are in your cloud"))
    }

    @Test
    fun freedUpNeverSaysVerifiedOfPhotosThatWentOnAQuickCheckWhicheverCloudTheyAreIn() {
        val records = (1L..3L).map {
            record(it, target = bucket.target, stamp = bucket.stamp, verifiedAt = 1_799_000_000_000L)
                .copy(lookedAfter = true, readLevel = if (it == 3L) com.markfoundry.gallery.freeup.ReadLevel.WHOLE else com.markfoundry.gallery.freeup.ReadLevel.QUICK)
        }
        val how = "For 2 of them the check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
        val own = FreedList.page(records, bucket, bucket.name, UTC, US).sections.single().onlyCopy
        val old = FreedList.page(records, bucket.copy(stamp = "repo:" + "cd".repeat(32)), bucket.name, UTC, US).sections.single().onlyCopy
        val off = FreedList.page(records, null, "", UTC, US, RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT)).sections.single().onlyCopy
        assertTrue(own, own.startsWith("They are in your cloud, checked on ") && own.contains(how))
        assertTrue(old, old.startsWith("They were checked in the cloud they were backed up to on ") && old.contains(how))
        assertTrue(off, off.startsWith("They were checked in your cloud on ") && off.contains(how))
        for (line in listOf(own, old, off)) assertFalse(line, line.contains("verified"))
    }

    @Test
    fun freedUpForTheBackupsBucketThatCannotBeUsedNowSaysYourBucketAndThatItCannotBeUsed() {
        val records = (1L..3L).map { record(it, target = bucket.target, stamp = bucket.stamp, verifiedAt = 1_799_000_000_000L).copy(lookedAfter = true) }
        fun section(refused: RefusedBucket, of: List<FreeUpRecord> = records) = FreedList.page(of, null, "", UTC, US, refused).sections
        // Consent off: still "your bucket", that it cannot be used now with the fix, and the Cloud library once it can be.
        val off = section(RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT)).single()
        assertEquals("In your cloud", off.title)
        assertTrue(off.onlyCopy, off.onlyCopy.startsWith("They were verified in your cloud on "))
        assertTrue(off.onlyCopy, off.onlyCopy.endsWith(" Your cloud cannot be used now: cloud backup is not allowed. Allow this cloud in Backup."))
        assertFalse(off.onlyCopy, off.onlyCopy.contains("no longer uses") || off.onlyCopy.contains("They are in"))
        assertEquals(
            "A photo still in Trash comes back with Restore in Trash. A photo already emptied from Trash comes back from the Cloud library once your cloud can be used again, if your backup still uses the key it was backed up under: pick it and use Restore.",
            off.howToGetBack,
        )
        assertFalse(off.current)
        assertTrue(off.months.flatMap { it.rows }.all { it.copy.isEmpty() && it.open == null })
        // The saved key, a newer format, the place: where to see why.
        val key = section(RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_WRONG_KEY)).single()
        assertTrue(key.onlyCopy, key.onlyCopy.endsWith(" Your cloud cannot be used now. Open Backup to see why."))
        // One whose copy could not be looked at after its move: a past check, and that.
        val unlooked = section(RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT), records + record(6, target = bucket.target, stamp = bucket.stamp, verifiedAt = 1_799_000_000_000L)).single()
        assertTrue(unlooked.onlyCopy, unlooked.onlyCopy.contains("The copy of 1 of them could not be looked at after its move."))
        // First, before a drive's freed later; and a refused bucket they were not moved against is as with no backup.
        val withDrive = section(RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT), records + record(9, freedAt = 1_900_000_000_000L))
        assertEquals("In your cloud", withDrive.first().title)
        val other = section(RefusedBucket(FreeUpDestination.BUCKET_PREFIX + "s3.example.invalid/other/", FreeUpRefusal.BUCKET_NO_CONSENT)).single()
        assertEquals(BucketText.FREED_OTHER_SECTION, other.title)
        // The summary carries it to the screen, only when there is no destination.
        val refused = RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT)
        assertEquals(refused, FreeUpCounts.summary(records, null, 0L, refused, inFull = false).refusedBucket)
        assertEquals(null, FreeUpCounts.summary(records, bucket, 0L, refused, inFull = false).refusedBucket)
    }

    @Test
    fun aCheckThatLeftLongReadsForTheForegroundSaysSoAndHowToGoOn() {
        val p = page(ui().copy(check = com.markfoundry.gallery.freeup.FreeUpCheckState(lastEnd = CheckEnd.DONE, waitingLong = 2)))
        val limit = BucketText.wholeUpTo(US)
        assertTrue(
            p.everyText().toString(),
            p.everyText().contains("2 items over $limit were not read in full yet: a read that long runs only while the check shows its notification, until it ends. Check again with this screen open."),
        )
        assertTrue(page(ui().copy(check = com.markfoundry.gallery.freeup.FreeUpCheckState(lastEnd = CheckEnd.DONE))).everyText().none { it.contains("not read in full yet") })
    }

    @Test
    fun chooseSaysWhatTheCheckDownloadsAndWhichVideosAreOnlySpotChecked() {
        val offer = anOffer(count = 4, bytes = 1_000_000_000L).copy(destination = bucket, readBackBytes = 1_200_000_000L, spotChecked = 2)
        val texts = page(ui(offer = offer)).everyText()
        assertTrue(texts.toString(), texts.contains("The check will download about 1.2 GB from your cloud to read the copies back."))
        val limit = BucketText.wholeUpTo(US)
        assertTrue(texts.toString(), texts.contains("2 items over $limit are spot-checked: their start and end are read back. Turn on Check videos in full to read them whole."))
        assertEquals("1 item over $limit is spot-checked: its start and end are read back. Turn on Check videos in full to read it whole.", BucketText.spotChecked(1, US))
        // Videos checked in full: no spot-check line; nothing to read: no download line.
        val none = page(ui(offer = offer.copy(readBackBytes = 0, spotChecked = 0))).everyText()
        assertTrue(none.none { it.startsWith("The check will download") || it.contains("spot-checked") })
        // The move's confirm says how each was verified, from the records: read whole, or spot-checked and the checksum, never one phrase.
        assertTrue(BucketText.moveBody(null, 3, 0, US).contains("Each one was read back from your cloud in full and matched this phone's file. Your cloud is looked at again just before and after each request."))
        assertEquals(
            "2 were read back from your cloud in full and matched this phone's file. 1 item over $limit was spot-checked: its start and end were read back and " +
                "matched this phone's file there, and the fingerprint your backup recorded matched the whole file. Its middle was not read.",
            BucketText.readBackLine(3, 1, US),
        )
        assertEquals(
            "2 items over $limit were spot-checked: their start and end were read back and matched this phone's file there, and the fingerprint your backup " +
                "recorded matched each whole file. Their middle was not read.",
            BucketText.readBackLine(2, 2, US),
        )
        // The download is what the package's read-back asks for, and the switch is off unless turned on.
        assertEquals(com.markfoundry.sealedbucket.backup.cloud.library.CopyReadBack(), com.markfoundry.gallery.freeup.BucketCopies.readBack(inFull = false))
        assertTrue(com.markfoundry.gallery.freeup.BucketCopies.readBack(inFull = true).inFull)
        assertFalse(com.markfoundry.gallery.freeup.FreeUpOptions().checkVideosInFull)
    }

    @Test
    fun theCardSaysWhatIsInTheBucket() {
        assertEquals("About 18.2 GB is in your cloud. Check it to free the space.", BucketText.cardStatus(null, 0, 0, 18_200_000_000L, US))
        assertEquals("Checking with your cloud: 212 of 1,240", BucketText.cardStatus(212 to 1_240, 0, 0, 0, US))
        assertEquals(FreeUpText.cardStatus(null, 5, 0, 0, US), BucketText.cardStatus(null, 5, 0, 9, US))
    }

    @Test
    fun everyButtonHasItsOwnStableTag() {
        val tags = FreeUpAction.entries.map { it.tag }
        assertEquals(tags.size, tags.toSet().size)
        assertTrue(tags.all { it.startsWith("freeup-") && it.endsWith("-btn") })
        val kept = FreeUpWhy.entries.map { KeptRow(it, 1, "").tag }
        assertEquals(kept.size, kept.toSet().size)
    }
}

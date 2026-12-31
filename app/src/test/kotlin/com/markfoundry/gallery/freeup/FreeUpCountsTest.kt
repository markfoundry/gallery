package com.markfoundry.gallery.freeup

import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The counts of the Ready, Result and Freed up screens and the Trash confirm, from the records alone. */
class FreeUpCountsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dest = FakeCopies.DEST
    private val now = FakeClock.NOW

    @Test
    fun theStoresSummaryCountsASpotCheckedCopyOnlyWhileTheKeptChoicesDoNotAskForItWhole() {
        val store = storeIn(tmp.root)
        store.put(listOf(rec(1, FreeUpState.VERIFIED), rec(2, FreeUpState.VERIFIED).copy(readLevel = ReadLevel.SPOT)))
        assertTrue(store.saveOptions(FreeUpOptions(checkVideosInFull = false)))
        val off = FreeUpCounts.summaryOf(store, dest, now, null)
        assertEquals(Triple(2, 1, setOf(1L, 2L)), Triple(off.verified, off.verifiedSpot, off.verifiedIds))
        assertTrue(store.saveOptions(FreeUpOptions(checkVideosInFull = true)))
        val on = FreeUpCounts.summaryOf(store, dest, now, null)
        assertEquals(Triple(1, 0, setOf(1L)), Triple(on.verified, on.verifiedSpot, on.verifiedIds))
    }

    private fun rec(id: Long, state: FreeUpState, why: FreeUpWhy? = null, group: String = "", expires: Long = 0, freedAt: Long = 0, target: String = dest.target) = FreeUpRecord(
        target, dest.stamp, id, "k$id", "n$id", "DCIM/Camera/", "image/jpeg", false, false, 1000 * id, 0, 0, "sha", "p$id", false, id, group, state,
        why = why, verifiedAt = now - 3_600_000, expiresSec = expires, freedAt = freedAt,
        readLevel = ReadLevel.WHOLE,
    )

    @Test
    fun onlyWhatCanReallyMoveCountsAsCheckedAndTrashEndsAtTheEarliest() {
        val records = listOf(
            rec(1, FreeUpState.VERIFIED),
            rec(2, FreeUpState.VERIFIED, group = "pair"),
            rec(3, FreeUpState.NO_MATCH, FreeUpWhy.COPY_DIFFERENT, group = "pair"),
            rec(4, FreeUpState.NO_MATCH, FreeUpWhy.COPY_NOT_CHECKED),
            rec(5, FreeUpState.IN_TRASH, expires = 2_000),
            rec(6, FreeUpState.IN_TRASH, expires = 1_000),
            rec(7, FreeUpState.FREED, freedAt = 5),
            rec(8, FreeUpState.LEFT, FreeUpWhy.ALREADY_IN_TRASH),
            rec(9, FreeUpState.MOVING),
            rec(10, FreeUpState.VERIFIED, target = "saf:other"),
        )
        val s = FreeUpCounts.summary(records, dest, now, inFull = false)
        assertEquals(1, s.verified)
        assertEquals(1000, s.verifiedBytes)
        assertEquals(now - 3_600_000 + FreeUpLimits.VALID_MS, s.verifiedUntilMs)
        assertEquals(mapOf(FreeUpWhy.COPY_DIFFERENT to 1, FreeUpWhy.COPY_NOT_CHECKED to 1), s.noMatch)
        assertEquals(1, s.backUpAgain)
        assertEquals(2, s.inTrash)
        assertEquals(11_000, s.inTrashBytes)
        assertEquals(1_000, s.trashEndsSec)
        assertEquals(1, s.freed)
        assertEquals(1, s.left)
        assertEquals(1, s.moving)
        assertEquals(FreeUpSummary(destination = null), FreeUpCounts.summary(records, null, now, inFull = false))
    }

    @Test
    fun theTrashNoteCountsOnlyWhatFreeUpSpaceMovedThereAndWhenItWasChecked() {
        val day = FakeClock.DAY
        val records = listOf(
            rec(1, FreeUpState.IN_TRASH),
            rec(2, FreeUpState.LEFT, FreeUpWhy.ALREADY_IN_TRASH),
            rec(3, FreeUpState.IN_TRASH, target = "saf:old"),
            rec(4, FreeUpState.IN_TRASH).copy(verifiedAt = now - 3 * day),
            rec(5, FreeUpState.IN_TRASH).copy(verifiedAt = 0),
        )
        // Every row in Trash as Free up space left it (the rows are what MediaStore says: theNoteVouchesOnlyForRowsStill...).
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        val one = FreeUpCounts.trashNote(records, listOf(1L, 2L), dest, rows = rows)!!
        assertEquals(1, one.count)
        assertEquals(now - 3_600_000, one.firstCheckedMs)
        assertEquals(now - 3_600_000, one.lastCheckedMs)
        assertEquals("Stick", one.destination)
        assertFalse(one.looked)
        assertNull(FreeUpCounts.trashNote(records, listOf(2L), dest, rows = rows))
        // Of another drive: not named, and never looked at, whatever a look says.
        val other = FreeUpCounts.trashNote(records, listOf(1L, 3L), dest, mapOf("p1" to CopyLook.THERE, "p3" to CopyLook.THERE), rows)!!
        assertEquals(2, other.count)
        assertEquals("", other.destination)
        assertFalse(other.looked)
        assertTrue(FreeUpCounts.trashCopies(records, listOf(1L, 3L), dest, rows).isEmpty())
        // Of the current drive: what the listing found now, and the oldest and newest check (a record with no time dates nothing).
        assertEquals(mapOf("p1" to 1000L, "p4" to 4000L, "p5" to 5000L), FreeUpCounts.trashCopies(records, listOf(1L, 4L, 5L), dest, rows))
        val looked = FreeUpCounts.trashNote(records, listOf(1L, 4L, 5L), dest, mapOf("p1" to CopyLook.THERE, "p4" to CopyLook.OTHER_SIZE, "p5" to CopyLook.NOT_CHECKED), rows)!!
        assertTrue(looked.looked)
        assertEquals(1, looked.notFound)
        assertEquals(1, looked.notListed)
        assertEquals(now - 3 * day, looked.firstCheckedMs)
        assertEquals(now - 3_600_000, looked.lastCheckedMs)
        // A listing that failed for every copy is not a look.
        assertFalse(FreeUpCounts.trashNote(records, listOf(1L), dest, mapOf("p1" to CopyLook.NOT_CHECKED), rows)!!.looked)
    }

    @Test
    fun theTrashLineStatesAPastCheckAndWhetherTheDriveWasLookedAtNow() {
        val uk = Locale.UK
        val utc = TimeZone.getTimeZone("UTC")
        val hour = 3_600_000L
        fun line(note: FreeUpTrashNote) = FreeUpTrashText.confirmLine(note, uk, utc)
        val lines = listOf(
            line(FreeUpTrashNote(1, "Stick", now - hour, now - hour)),
            line(FreeUpTrashNote(9790, "", now - 7 * FakeClock.DAY, now)),
            line(FreeUpTrashNote(2, "Stick", now - hour, now - hour, looked = true)),
            line(FreeUpTrashNote(5, "Stick", now - hour, now - hour, looked = true, notFound = 3, notListed = 2)),
            line(FreeUpTrashNote(1, "Stick")),
        )
        assertEquals(
            "1 of these was freed up. It was checked against its copy on Stick on 27 Dec 2026. Stick is not connected or could not be read, so its copy was not looked at now.",
            lines[0],
        )
        assertEquals(
            "9,790 of these were freed up. They were checked against their copies on the drive they were backed up to between 20 Dec 2026 and 27 Dec 2026. The copies were not looked at now.",
            lines[1],
        )
        assertEquals("2 of these were freed up. They were checked against their copies on Stick on 27 Dec 2026. Just now Stick listed every copy with the same size.", lines[2])
        assertEquals(
            "5 of these were freed up. They were checked against their copies on Stick on 27 Dec 2026. Just now 3 of the copies were missing on Stick or had another size. 2 of the copies could not be looked at.",
            lines[3],
        )
        assertEquals("1 of these was freed up. It was checked against its copy on Stick. Stick is not connected or could not be read, so its copy was not looked at now.", lines[4])
        // A past check, never a promise about now.
        lines.forEach { assertFalse(it, it.contains("only copy") || it.contains("copy is on") || it.contains("copies are on")) }
    }

    @Test
    fun aTrashNoteNeverVouchesForPhotosWhoseBucketCopyWasNotFoundAfterTheirMove() {
        val bucket = FakeBucketSession.DEST
        val records = listOf(
            rec(1, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, batch = "m1/0", lookedAfter = true),
            rec(2, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, batch = FreeUpMover.goneBatchOf("m1"), lookedAfter = true),
            rec(3, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, batch = "m1/0"),
        )
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        val utc = TimeZone.getTimeZone("UTC")
        fun line(n: FreeUpTrashNote, one: Boolean = false) = FreeUpTrashText.confirmLine(n, Locale.UK, utc, ofOne = one)
        // Only the gone one: the confirm still asks, says its copy was not found and that the delete is for good, and vouches for nothing.
        val gone = FreeUpCounts.trashNote(records, listOf(2L), bucket, rows = rows)!!
        assertEquals(0, gone.count)
        assertEquals(1, gone.gone)
        assertTrue(DeleteNote.ask(DeleteNote(gone), setting = false))
        assertFalse(DeleteNote.looks(DeleteNote(gone)))
        assertEquals(
            "1 of these has no copy in your cloud: it was not found there after Free up space moved it here. Deleting it is permanent, and nothing can bring it back.",
            line(gone),
        )
        assertEquals(
            "Its copy was not found in your cloud after Free up space moved it here, so it has no copy there. Deleting it is permanent, and nothing can bring it back.",
            line(gone, one = true),
        )
        // With one vouched for and one whose copy could not be looked at after its move.
        val all = FreeUpCounts.trashNote(records, listOf(1L, 2L, 3L), bucket, rows = rows)!!
        assertEquals(2, all.count)
        assertEquals(1, all.gone)
        assertEquals(1, all.notLookedAfter)
        assertEquals(
            "1 of these has no copy in your cloud: it was not found there after Free up space moved it here. Deleting it is permanent, and nothing can bring it back. " +
                "2 of these were freed up. They were verified against their copies in your cloud on 27 Dec 2026. 1 of them could not be looked at in your cloud after the move. " +
                "Your cloud is not looked at for this.",
            line(all),
        )
    }

    @Test
    fun aGoneBucketPhotoAmongADrivesKeepsNoDriveFromTheConfirmsLook() {
        val bucket = FakeBucketSession.DEST
        val drivePhoto = rec(1, FreeUpState.IN_TRASH)
        val gonePhoto = rec(2, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, batch = FreeUpMover.goneBatchOf("m1"), lookedAfter = true)
        val records = listOf(drivePhoto, gonePhoto)
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        // The backup is the drive: its photo's copy is looked at, the gone one is said apart.
        assertEquals(mapOf(drivePhoto.destPath to drivePhoto.sizeBytes), FreeUpCounts.trashCopies(records, listOf(1L, 2L), dest, rows))
        val note = FreeUpCounts.trashNote(records, listOf(1L, 2L), dest, mapOf(drivePhoto.destPath to CopyLook.THERE), rows)!!
        assertTrue(note.looked)
        assertEquals(1, note.gone)
        assertFalse(FreeUpTrashText.confirmLine(note, Locale.UK, TimeZone.getTimeZone("UTC")).contains("not connected"))
    }

    @Test
    fun aBucketsTrashNoteForABucketOrKeyTheBackupNoLongerUsesNeverCallsItYourBucket() {
        val bucket = FakeBucketSession.DEST
        val records = listOf(rec(1, FreeUpState.IN_TRASH, target = bucket.target), rec(2, FreeUpState.IN_TRASH, target = bucket.target)).map { it.copy(stamp = bucket.stamp, lookedAfter = true) }
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        val utc = TimeZone.getTimeZone("UTC")
        assertFalse(FreeUpCounts.trashNote(records, listOf(1L, 2L), bucket, rows = rows)!!.elsewhere)
        // The same bucket under another key, a drive now, or no backup: the bucket they were backed up to, never "your bucket".
        for (now in listOf(bucket.copy(stamp = "repo:" + "cd".repeat(32)), dest, null)) {
            val note = FreeUpCounts.trashNote(records, listOf(1L, 2L), now, rows = rows)!!
            assertTrue("$now", note.elsewhere)
            assertEquals(
                "2 of these were freed up. They were verified against their copies in the cloud they were backed up to on 27 Dec 2026. " +
                    "Your backup no longer uses that cloud or key, so it is not looked at.",
                FreeUpTrashText.confirmLine(note, Locale.UK, utc),
            )
        }
        val one = FreeUpCounts.trashNote(records.take(1).map { it.copy(lookedAfter = false) }, listOf(1L), null, rows = rows)!!
        assertEquals(
            "1 of these was freed up. It was verified against its copy in the cloud it was backed up to on 27 Dec 2026. " +
                "Its copy could not be looked at in that cloud after the move. Your backup no longer uses that cloud or key, so it is not looked at.",
            FreeUpTrashText.confirmLine(one, Locale.UK, utc),
        )
    }

    @Test
    fun theSummaryCountsThePhotosInTrashOfABucketTheBackupNoLongerUsesApart() {
        val bucket = FakeBucketSession.DEST
        val old = FreeUpDestination.BUCKET_PREFIX + "s3.example.invalid/old/"
        fun of(id: Long, target: String = bucket.target, stamp: String = bucket.stamp, gone: Boolean = false) =
            rec(id, FreeUpState.IN_TRASH, target = target).copy(stamp = stamp, batch = if (gone) FreeUpMover.goneBatchOf("m$id") else "m$id/0", lookedAfter = gone)
        // Gone: one of this bucket, one of an old one. Not looked at: one of this bucket, one under another key of it.
        val records = listOf(of(1, gone = true), of(2, target = old, gone = true), of(3), of(4, stamp = "repo:" + "cd".repeat(32)))
        fun counts(s: FreeUpSummary) = listOf(s.copyGone, s.goneElsewhere, s.notLookedAfter, s.notLookedElsewhere)
        assertEquals(listOf(2, 1, 2, 1), counts(FreeUpCounts.summary(records, bucket, now, inFull = false)))
        // A drive now, or no backup: all of them.
        assertEquals(listOf(2, 2, 2, 2), counts(FreeUpCounts.summary(records, dest, now, inFull = false)))
        assertEquals(listOf(2, 2, 2, 2), counts(FreeUpCounts.summary(records, null, now, inFull = false)))
        // This bucket, which cannot be used now: only the old one's (no key can be told, so the other key's is this bucket's).
        assertEquals(listOf(2, 1, 2, 0), counts(FreeUpCounts.summary(records, null, now, RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT), inFull = false)))
    }

    @Test
    fun aTrashNoteForPhotosOfABucketTheBackupNoLongerUsesNeverSaysYourBucketInItsGoneOrNotLookedLine() {
        val bucket = FakeBucketSession.DEST
        val old = FreeUpDestination.BUCKET_PREFIX + "s3.example.invalid/old/"
        val utc = TimeZone.getTimeZone("UTC")
        val drivePhoto = rec(1, FreeUpState.IN_TRASH)
        val goneOld = rec(2, FreeUpState.IN_TRASH, target = old).copy(stamp = bucket.stamp, batch = FreeUpMover.goneBatchOf("m1"), lookedAfter = true)
        val goneHere = rec(3, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, batch = FreeUpMover.goneBatchOf("m1"), lookedAfter = true)
        val unlookedOld = rec(4, FreeUpState.IN_TRASH, target = old).copy(stamp = bucket.stamp, batch = "m1/0")
        val records = listOf(drivePhoto, goneOld, goneHere, unlookedOld)
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        fun note(ids: List<Long>, now: FreeUpDestination?) = FreeUpCounts.trashNote(records, ids, now, rows = rows)!!
        // A drive now, with a photo of an old bucket gone: the bucket it was backed up to, never "your bucket".
        val one = note(listOf(2L), dest)
        assertTrue(one.goneElsewhere)
        assertEquals(
            "1 of these has no copy in the cloud it was backed up to: it was not found there after Free up space moved it here. Deleting it is permanent, and nothing can bring it back.",
            FreeUpTrashText.confirmLine(one, Locale.UK, utc),
        )
        assertEquals(
            "Its copy was not found in the cloud it was backed up to after Free up space moved it here, so it has no copy there. Deleting it is permanent, and nothing can bring it back.",
            FreeUpTrashText.confirmLine(one, Locale.UK, utc, ofOne = true),
        )
        // This bucket's and an old one's: the line holds for both.
        val two = note(listOf(2L, 3L), bucket)
        assertTrue(two.goneElsewhere)
        assertTrue(FreeUpTrashText.confirmLine(two, Locale.UK, utc).startsWith("2 of these have no copy in the cloud they were backed up to: they were not found there after"))
        assertFalse(note(listOf(3L), bucket).goneElsewhere)
        // A drive's photo with an old bucket's not looked at after its move: that bucket, never "your bucket".
        val mixed = note(listOf(1L, 4L), dest)
        assertTrue(mixed.mixed && mixed.notLookedElsewhere)
        assertEquals(
            "2 of these were freed up. They were checked against their copies on the drive or cloud they were backed up to on 27 Dec 2026. The copies were not looked at now. " +
                "1 of them could not be looked at in that cloud after the move.",
            FreeUpTrashText.confirmLine(mixed, Locale.UK, utc),
        )
    }

    @Test
    fun aBucketsTrashNoteForTheBackupsBucketThatCannotBeUsedNowCallsItYourBucketAndSaysWhy() {
        val bucket = FakeBucketSession.DEST
        val records = listOf(rec(1, FreeUpState.IN_TRASH, target = bucket.target), rec(2, FreeUpState.IN_TRASH, target = bucket.target)).map { it.copy(stamp = bucket.stamp, lookedAfter = true) }
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        val utc = TimeZone.getTimeZone("UTC")
        fun note(refused: RefusedBucket, of: List<FreeUpRecord> = records) = FreeUpCounts.trashNote(of, of.map { it.mediaId }, null, rows = rows, refused = refused)!!
        // Consent off: still "your bucket", that it cannot be used now, and the fix.
        val off = note(RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT))
        assertFalse(off.elsewhere)
        assertEquals(FreeUpRefusal.BUCKET_NO_CONSENT, off.refusedNow)
        assertEquals(
            "2 of these were freed up. They were verified against their copies in your cloud on 27 Dec 2026. " +
                "Your cloud cannot be used now: cloud backup is not allowed. Allow this cloud in Backup.",
            FreeUpTrashText.confirmLine(off, Locale.UK, utc),
        )
        // The saved key, a newer format, the place: that it cannot be used now, and where to see why.
        for (why in listOf(FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_NEWER_FORMAT, FreeUpRefusal.CLOUD_DESTINATION)) {
            assertEquals(
                "$why",
                "2 of these were freed up. They were verified against their copies in your cloud on 27 Dec 2026. Your cloud cannot be used now. Open Backup to see why.",
                FreeUpTrashText.confirmLine(note(RefusedBucket(bucket.target, why)), Locale.UK, utc),
            )
        }
        // The viewer, with its copy not looked at after its move.
        val one = note(RefusedBucket(bucket.target, FreeUpRefusal.BUCKET_NO_CONSENT), records.take(1).map { it.copy(lookedAfter = false) })
        assertEquals(
            "Free up space moved this here. It was verified against its copy in your cloud on 27 Dec 2026. Its copy could not be looked at in your cloud after the move. " +
                "Your cloud cannot be used now: cloud backup is not allowed. Allow this cloud in Backup.",
            FreeUpTrashText.confirmLine(one, Locale.UK, utc, ofOne = true),
        )
        // A refused bucket they were not moved against: the bucket they were backed up to, as with no backup.
        val other = note(RefusedBucket(FreeUpDestination.BUCKET_PREFIX + "s3.example.invalid/other/", FreeUpRefusal.BUCKET_NO_CONSENT))
        assertTrue(other.elsewhere)
        assertNull(other.refusedNow)
        assertTrue(FreeUpTrashText.confirmLine(other, Locale.UK, utc).endsWith(FreeUpTrashText.BUCKET_ELSEWHERE))
    }

    @Test
    fun aTrashConfirmMixingTheBackupsOwnBucketWithAnOldOnesPhotosSaysEachGroupAsItIs() {
        val bucket = FakeBucketSession.DEST
        val records = listOf(
            rec(1, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, lookedAfter = true),
            rec(2, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, lookedAfter = true),
            // Moved against the same bucket under a key the backup has since replaced.
            rec(3, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = "repo:" + "cd".repeat(32), lookedAfter = true),
        )
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        val utc = TimeZone.getTimeZone("UTC")
        val note = FreeUpCounts.trashNote(records, listOf(1L, 2L, 3L), bucket, rows = rows)!!
        assertTrue(note.elsewhere)
        assertEquals(1, note.elsewhereCount)
        assertEquals(
            "3 of these were freed up. 2 were verified against their copies in your cloud on 27 Dec 2026. " +
                "1 was verified in a cloud, or under a key, that your backup no longer uses, so it is not looked at. ${FreeUpTrashText.BUCKET_NOT_LOOKED}",
            FreeUpTrashText.confirmLine(note, Locale.UK, utc),
        )
        // All of the old one: as before.
        val old = FreeUpCounts.trashNote(records.drop(2), listOf(3L), bucket, rows = rows)!!
        assertTrue(FreeUpTrashText.confirmLine(old, Locale.UK, utc).endsWith(FreeUpTrashText.BUCKET_ELSEWHERE))
    }

    @Test
    fun aTrashNoteNeverSaysAQuickCheckedCopyWasVerifiedAgainstAndSaysHowItWasChecked() {
        val bucket = FakeBucketSession.DEST
        fun moved(id: Long, level: ReadLevel) = rec(id, FreeUpState.IN_TRASH, target = bucket.target).copy(stamp = bucket.stamp, lookedAfter = true, readLevel = level)
        val records = listOf(moved(1, ReadLevel.QUICK), moved(2, ReadLevel.QUICK), moved(3, ReadLevel.WHOLE))
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        val utc = TimeZone.getTimeZone("UTC")
        fun line(ids: List<Long>, of: List<FreeUpRecord> = records, one: Boolean = false) =
            FreeUpTrashText.confirmLine(FreeUpCounts.trashNote(of, ids, bucket, rows = rows)!!, Locale.UK, utc, ofOne = one)
        val how = "the check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
        assertEquals(2, FreeUpCounts.trashNote(records, listOf(1L, 2L, 3L), bucket, rows = rows)!!.quick)
        assertEquals("3 of these were freed up. They were checked in your cloud on 27 Dec 2026. For 2 of them $how ${FreeUpTrashText.BUCKET_NOT_LOOKED}", line(listOf(1L, 2L, 3L)))
        assertEquals("2 of these were freed up. They were checked in your cloud on 27 Dec 2026. For 1 of them $how ${FreeUpTrashText.BUCKET_NOT_LOOKED}", line(listOf(2L, 3L)))
        assertEquals(
            "Free up space moved this here. It was checked in your cloud on 27 Dec 2026. That check compared the size and checksum the cloud reports for the copy. " +
                "It did not read the copy back. ${FreeUpTrashText.BUCKET_NOT_LOOKED}",
            line(listOf(1L), one = true),
        )
        // One that was read back is said as before.
        assertEquals("Free up space moved this here. It was verified against its copy in your cloud on 27 Dec 2026. ${FreeUpTrashText.BUCKET_NOT_LOOKED}", line(listOf(3L), one = true))
        // Under a key the backup no longer uses, alone and beside the backup's own: never "verified" either.
        val old = records.map { if (it.mediaId == 2L) it.copy(stamp = "repo:" + "cd".repeat(32)) else it }
        assertEquals(
            "3 of these were freed up. 2 were checked in your cloud on 27 Dec 2026. 1 was checked in a cloud, or under a key, that your backup no longer uses, so it is not looked at. " +
                "For 2 of them $how ${FreeUpTrashText.BUCKET_NOT_LOOKED}",
            line(listOf(1L, 2L, 3L), old),
        )
        assertEquals(
            "Free up space moved this here. It was checked in the cloud it was backed up to on 27 Dec 2026. That check compared the size and checksum the cloud reports for the copy. " +
                "It did not read the copy back. ${FreeUpTrashText.BUCKET_ELSEWHERE}",
            line(listOf(2L), old, one = true),
        )
        for (ids in listOf(listOf(1L), listOf(1L, 2L), listOf(1L, 2L, 3L))) for (of in listOf(records, old)) assertFalse(line(ids, of).contains("verified"))
    }

    @Test
    fun aBucketsTrashNoteSaysWhenItsCopiesWereVerifiedAndNeverThatItWasLookedAtOrNotConnected() {
        val bucket = FakeBucketSession.DEST
        // Looked at after their move, and there (the look that could not be made is aTrashNoteNeverVouches...'s).
        val records = listOf(rec(1, FreeUpState.IN_TRASH, target = bucket.target), rec(2, FreeUpState.IN_TRASH, target = bucket.target)).map { it.copy(stamp = bucket.stamp, lookedAfter = true) }
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it) }
        // Whatever a look says, and whatever the backup goes to now: a bucket's copies are not looked at here.
        for (current in listOf(bucket, dest, null)) {
            val note = FreeUpCounts.trashNote(records, listOf(1L, 2L), current, mapOf("p1" to CopyLook.THERE, "p2" to CopyLook.MISSING), rows)!!
            assertTrue(note.bucket)
            assertFalse(note.looked)
            assertEquals(0, note.notFound + note.notListed)
        }
        val note = FreeUpCounts.trashNote(records, listOf(1L, 2L), bucket, rows = rows)!!
        assertFalse("no \"Looking at\" the bucket", DeleteNote.looks(DeleteNote(note)))
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals(
            "2 of these were freed up. They were verified against their copies in your cloud on 27 Dec 2026. Your cloud is not looked at for this.",
            FreeUpTrashText.confirmLine(note, Locale.UK, utc, looking = true),
        )
        val one = FreeUpCounts.trashNote(records, listOf(1L), bucket, rows = rows)!!
        assertEquals(
            "Free up space moved this here. It was verified against its copy in your cloud on 27 Dec 2026. Your cloud is not looked at for this.",
            FreeUpTrashText.confirmLine(one, Locale.UK, utc, ofOne = true),
        )
        // A drive's note is still worth a look.
        val drive = rec(3, FreeUpState.IN_TRASH)
        assertTrue(DeleteNote.looks(DeleteNote(FreeUpCounts.trashNote(listOf(drive), listOf(3L), dest, rows = mapOf(3L to trashedRow(drive))))))
        // Some of a drive's and some of a bucket's: neither is named, and neither is looked at.
        val both = records + drive
        val mixed = FreeUpCounts.trashNote(both, listOf(1L, 2L, 3L), dest, mapOf("p3" to CopyLook.THERE), both.associate { it.mediaId to trashedRow(it) })!!
        assertTrue(mixed.mixed)
        assertFalse(mixed.bucket || mixed.looked)
        assertEquals(
            "3 of these were freed up. They were checked against their copies on the drive or cloud they were backed up to on 27 Dec 2026. The copies were not looked at now.",
            FreeUpTrashText.confirmLine(mixed, Locale.UK, utc),
        )
        // With a bucket's whose copy could not be looked at after its move: said among a drive's too, as "your bucket" only when it is
        // the backup's now (with the drive the backup's, it is the bucket they were backed up to).
        val unlooked = listOf(records[0].copy(lookedAfter = false), records[1], drive)
        for ((now, which) in listOf(bucket to "your", dest to "that")) {
            val mixedUnlooked = FreeUpCounts.trashNote(unlooked, listOf(1L, 2L, 3L), now, mapOf("p3" to CopyLook.THERE), unlooked.associate { it.mediaId to trashedRow(it) })!!
            assertEquals(
                "$now",
                "3 of these were freed up. They were checked against their copies on the drive or cloud they were backed up to on 27 Dec 2026. The copies were not looked at now. " +
                    "1 of them could not be looked at in $which cloud after the move.",
                FreeUpTrashText.confirmLine(mixedUnlooked, Locale.UK, utc),
            )
        }
    }

    @Test
    fun theFreedListIsNewestFirstAndShowThemIsThisDestinationsOnly() {
        val records = listOf(rec(1, FreeUpState.FREED, freedAt = 5), rec(2, FreeUpState.FREED, freedAt = 9), rec(3, FreeUpState.NO_MATCH, FreeUpWhy.COPY_MISSING), rec(4, FreeUpState.NO_MATCH, FreeUpWhy.COPY_MISSING, target = "saf:old"), rec(5, FreeUpState.NO_MATCH, FreeUpWhy.COPY_MISSING).copy(stamp = "vol:formatted"))
        assertEquals(listOf(2L, 1L), FreeUpCounts.freed(records).map { it.mediaId })
        assertEquals(listOf(3L), FreeUpCounts.noMatches(records, dest).map { it.mediaId })
    }

    /** A row in Trash for [r] as Free up space left it, trashed [laterMs] after its expiry date's trash. */
    private fun trashedRow(r: FreeUpRecord, size: Long = r.sizeBytes, laterMs: Long = 0) =
        LocalRow(r.mediaId, size, r.modifiedMs / 1000, 7, trashed = true, expiresSec = r.expiresSec + laterMs / 1000, volume = "external_primary")

    @Test
    fun aPhotoMaybeMovedAfterItChangedIsInTheNoteApartWhileItIsInThatTrash() {
        val records = listOf(
            rec(1, FreeUpState.IN_TRASH, expires = 2_000_000),
            rec(2, FreeUpState.LEFT, FreeUpWhy.CHANGED_THEN_TRASHED, expires = 2_000_000),
            rec(3, FreeUpState.LEFT, FreeUpWhy.CHANGED_THEN_TRASHED, expires = 2_000_000),
        )
        assertEquals(listOf(1L, 2L, 3L), FreeUpCounts.atDelete(records, listOf(1L, 2L, 3L)).map { it.mediaId })
        val utc = TimeZone.getTimeZone("UTC")
        // 3 was taken out and trashed again since: no longer what Free up space found.
        val rows: Map<Long, LocalRow?> = records.associate { it.mediaId to trashedRow(it, laterMs = if (it.mediaId == 3L) 60_000 else 0) }
        val alone = FreeUpCounts.trashNote(records, listOf(2L, 3L), dest, rows = rows)!!
        assertEquals(0 to 1, alone.count to alone.changedThenTrashed)
        assertTrue(DeleteNote.ask(DeleteNote(alone), setting = false))
        assertEquals(
            "1 of these may have been moved here by Free up space or another app after it changed: it has no checked copy.",
            FreeUpTrashText.confirmLine(alone, Locale.UK, utc),
        )
        assertEquals("It may have been moved here by Free up space or another app after it changed: it has no checked copy.", FreeUpTrashText.confirmLine(alone, Locale.UK, utc, ofOne = true))
        assertNull(FreeUpCounts.trashNote(records, listOf(3L), dest, rows = rows))
        val both = FreeUpCounts.trashNote(records, listOf(1L, 2L), dest, rows = rows)!!
        assertEquals(1 to 1, both.count to both.changedThenTrashed)
        assertTrue(FreeUpTrashText.confirmLine(both, Locale.UK, utc).endsWith(" 1 of these may have been moved here by Free up space or another app after it changed: it has no checked copy."))
    }

    @Test
    fun theNoteVouchesOnlyForRowsStillAsFreeUpSpaceLeftThem() {
        val records = listOf(
            rec(1, FreeUpState.IN_TRASH, expires = 2_000_000),
            rec(2, FreeUpState.IN_TRASH, expires = 2_000_000), // put back, edited and trashed again
            rec(3, FreeUpState.IN_TRASH, expires = 2_000_000), // put back and trashed again, unchanged
            rec(4, FreeUpState.LEFT, FreeUpWhy.CHANGED_WHILE_MOVED, expires = 2_000_000), // changed while moved, still there
            rec(5, FreeUpState.LEFT, FreeUpWhy.CHANGED_WHILE_MOVED, expires = 2_000_000), // ...then taken out and trashed again
        )
        val rows = mapOf(
            1L to trashedRow(records[0]),
            2L to trashedRow(records[1], size = 999),
            3L to trashedRow(records[2], laterMs = 86_400_000),
            4L to trashedRow(records[3]),
            5L to trashedRow(records[4], laterMs = 60_000),
        )
        val ids = (1L..5L).toList()
        val note = FreeUpCounts.trashNote(records, ids, dest, rows = rows)!!
        assertEquals(1, note.count)
        assertEquals(1, note.changed)
        assertEquals(mapOf("p1" to 1000L), FreeUpCounts.trashCopies(records, ids, dest, rows))
        assertEquals(listOf(2L, 3L), FreeUpCounts.notOursAnyMore(records, ids, rows).map { it.mediaId })
        assertTrue(FreeUpCounts.notOursAnyMore(records, ids, rows).all { it.state == FreeUpState.LEFT && it.why == FreeUpWhy.PHOTO_CHANGED })
        // Only the changed one: the confirm still asks, and says it has no checked copy.
        val onlyChanged = FreeUpCounts.trashNote(records, listOf(4L), dest, rows = rows)!!
        assertEquals(0, onlyChanged.count)
        assertEquals(1, onlyChanged.changed)
        // None of them as Free up space left them: no note at all.
        assertNull(FreeUpCounts.trashNote(records, listOf(2L, 3L, 5L), dest, rows = rows))
        // MediaStore did not answer: nothing is counted and nothing looked at; the note says it cannot tell, and the confirm asks.
        val unknown = FreeUpCounts.trashNote(records, ids, dest, rows = null)!!
        assertTrue(unknown.unknown)
        assertEquals(0, unknown.count)
        assertEquals(FreeUpTrashText.UNKNOWN, FreeUpTrashText.confirmLine(unknown))
        assertTrue(FreeUpCounts.trashCopies(records, ids, dest, null).isEmpty())
        assertNull(FreeUpCounts.trashNote(records, listOf(99L), dest, rows = null)) // nothing of Free up space's among them
        // A row MediaStore gives with no size is left out of the rows (LocalOriginals.rows): that one cannot be told, so the confirm
        // asks, also when it is the changed one with no checked copy, and with the setting that skips the confirm off.
        assertTrue(FreeUpCounts.trashNote(records, listOf(4L), dest, rows = rows - 4L)!!.unknown)
        assertTrue(FreeUpCounts.trashNote(records, ids, dest, rows = rows - 4L)!!.unknown)
        assertTrue(FreeUpCounts.trashNote(records, ids, dest, rows = rows - 1L)!!.unknown)
        assertFalse(note.unknown)
        assertNull(FreeUpCounts.trashNote(records, listOf(99L), dest, rows = rows - 4L)) // none of Free up space's left out
        // A record still MOVING (a full disk or a kill left it unsettled): whether its bytes in Trash are the checked ones is not
        // known, so the note is unknown and the confirm asks.
        val moving = rec(6, FreeUpState.MOVING, expires = 2_000_000)
        val withMoving = records + moving
        val movingRows = rows + (6L to trashedRow(moving))
        assertTrue(FreeUpCounts.trashNote(withMoving, listOf(6L), dest, rows = movingRows)!!.unknown)
        assertTrue(FreeUpCounts.trashNote(withMoving, ids + 6L, dest, rows = movingRows)!!.unknown)
        assertFalse(FreeUpCounts.trashNote(withMoving, ids, dest, rows = movingRows)!!.unknown) // not among those deleted
    }

    @Test
    fun theLineSaysWhichHaveNoCheckedCopyAndSpeaksOfOnePhotoInTheViewer() {
        val uk = Locale.UK
        val utc = TimeZone.getTimeZone("UTC")
        val hour = 3_600_000L
        fun line(note: FreeUpTrashNote, one: Boolean = false) = FreeUpTrashText.confirmLine(note, uk, utc, ofOne = one)
        assertEquals("3 of these were moved here by Free up space after they changed: they have no checked copy.", line(FreeUpTrashNote(0, "", changed = 3)))
        assertEquals("1 of these was moved here by Free up space after it changed: it has no checked copy.", line(FreeUpTrashNote(0, "", changed = 1)))
        assertEquals(
            "2 of these were freed up. They were checked against their copies on Stick on 27 Dec 2026. Stick is not connected or could not be read, so the copies were not looked at now. 1 of these was moved here by Free up space after it changed: it has no checked copy.",
            line(FreeUpTrashNote(2, "Stick", now - hour, now - hour, changed = 1)),
        )
        assertEquals(
            "Free up space moved this here. It was checked against its copy on Stick on 27 Dec 2026. Just now Stick listed the copy with the same size.",
            line(FreeUpTrashNote(1, "Stick", now - hour, now - hour, looked = true), one = true),
        )
        assertEquals(
            "Free up space moved this here. It was checked against its copy on Stick on 27 Dec 2026. Just now the copy was missing on Stick or had another size.",
            line(FreeUpTrashNote(1, "Stick", now - hour, now - hour, looked = true, notFound = 1), one = true),
        )
        assertEquals("It was moved here by Free up space after it changed: it has no checked copy.", line(FreeUpTrashNote(0, "", changed = 1), one = true))
        val start = FreeUpTrashText.changedAtStart(2, uk)
        assertEquals("2 photos changed while Free up space moved them to Trash. They have no checked copy, so they are being put back.", start)
        assertEquals("A photo changed while Free up space moved it to Trash. It has no checked copy, so it is being put back.", FreeUpTrashText.changedAtStart(1, uk))
    }

    /** An engine for the confirm's decision: its note, or a failure reading the store. */
    private class NoteOnly(private val note: FreeUpTrashNote?, private val fails: Boolean = false) : FreeUpEngine by unsupported {
        var looks = 0

        override suspend fun trashNote(ids: Collection<Long>): FreeUpTrashNote? = if (fails) throw java.io.IOException("store") else note

        override suspend fun trashLook(ids: Collection<Long>): FreeUpTrashNote? {
            looks++
            return note?.copy(looked = true)
        }
    }


    @Test
    fun aDeleteAsksForWhatFreeUpSpaceMovedOrCannotTellWhateverTheSetting() = kotlinx.coroutines.runBlocking {
        val freed = FreeUpTrashNote(1, "Stick", now, now)
        val none = DeleteNote.of(NoteOnly(null), listOf(1L))
        assertFalse(DeleteNote.ask(none, setting = false)) // nothing of Free up space's, setting off: deleted at once
        assertTrue(DeleteNote.ask(none, setting = true))
        assertNull(none.line())
        val moved = DeleteNote.of(NoteOnly(freed), listOf(1L))
        assertTrue(DeleteNote.ask(moved, setting = false)) // the viewer's and the Trash screen's forced confirm
        assertTrue(moved.line(ofOne = true)!!.startsWith("Free up space moved this here."))
        val broken = DeleteNote.of(NoteOnly(null, fails = true), listOf(1L))
        assertTrue(broken.unknown)
        assertTrue(DeleteNote.ask(broken, setting = false)) // a store that cannot be read never deletes without asking
        assertEquals(FreeUpTrashText.UNKNOWN, broken.line())
        val rowsUnread = DeleteNote.of(NoteOnly(FreeUpTrashNote(0, "", unknown = true)), listOf(1L))
        assertTrue(rowsUnread.unknown) // the Trash could not be read: asked, and said so
        assertTrue(DeleteNote.ask(rowsUnread, setting = false))
        assertEquals(FreeUpTrashText.UNKNOWN, rowsUnread.line())
        val engine = NoteOnly(freed)
        assertTrue(DeleteNote.of(engine, listOf(1L), look = true).note!!.looked)
        assertEquals(1, engine.looks)
    }

    @Test
    fun theConfirmOpensWithThePastCheckAndSaysTheDriveIsBeingLookedAtUntilTheLookEnds() = kotlinx.coroutines.runBlocking {
        val freed = DeleteNote.of(NoteOnly(FreeUpTrashNote(2, "Stick", now, now)), listOf(1L, 2L))
        assertTrue(DeleteNote.looks(freed))
        val quick = freed.copy(looking = true).line(ofOne = false)!!
        assertTrue(quick, quick.contains("They were checked against their copies on Stick"))
        assertTrue(quick, quick.endsWith("Looking at Stick now."))
        assertFalse(quick, quick.contains("not connected")) // nothing is said about the drive before it was looked at
        // A look that failed leaves the quick note, now saying the copies were not looked at.
        val failed = DeleteNote.after(freed.copy(looking = true), DeleteNote(null, unknown = true))
        assertTrue(failed.line()!!.endsWith("Stick is not connected or could not be read, so the copies were not looked at now."))
        val looked = DeleteNote(FreeUpTrashNote(2, "Stick", now, now, looked = true))
        assertEquals(looked, DeleteNote.after(freed.copy(looking = true), looked))
        // Only freed-up items are worth a look: a changed one has no copy.
        assertFalse(DeleteNote.looks(DeleteNote(FreeUpTrashNote(0, "Stick", changed = 1))))
        assertFalse(DeleteNote.looks(DeleteNote(null, unknown = true)))
    }

    @Test
    fun aCheckedPhotoWhoseCopyIsBeingDeletedFromTheCloudIsNotCountedAsChecked() {
        val bucket = FakeBucketSession.DEST
        fun of(id: Long) = rec(id, FreeUpState.VERIFIED, target = bucket.target).copy(stamp = bucket.stamp, destPath = FakeBucketSession.pathOf(id))
        val records = listOf(of(1), of(2), of(3))
        fun ids(leaving: Set<String>?) = FreeUpCounts.summary(records, bucket, now, inFull = false, leaving = leaving).verifiedIds
        assertEquals(setOf(1L, 2L, 3L), ids(emptySet()))
        assertEquals("a delete of 2 waits to be sent", setOf(1L, 3L), ids(setOf(FakeBucketSession.pathOf(2).substringAfterLast('/'))))
        assertEquals("the saved requests cannot be read: nothing is counted", emptySet<Long>(), ids(null))
    }
}

/** Every [FreeUpEngine] call throws: a fake overrides only what its test uses. */
private val unsupported: FreeUpEngine = java.lang.reflect.Proxy.newProxyInstance(
    FreeUpEngine::class.java.classLoader,
    arrayOf(FreeUpEngine::class.java),
    java.lang.reflect.InvocationHandler { _, _, _ -> throw UnsupportedOperationException() },
) as FreeUpEngine

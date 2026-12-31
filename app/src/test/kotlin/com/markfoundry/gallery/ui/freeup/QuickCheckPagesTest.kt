package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.CheckMethod
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpDestination
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpState
import com.markfoundry.gallery.freeup.ReadLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Quick check's words on the pages (docs/FREE_UP_SPACE.md section 16): what it will do, what it did, and when it stopped itself. */
class QuickCheckPagesTest {
    private val bucket = FreeUpDestination(target = "cloud:s3.example.invalid/photos/", stamp = "repo:" + "ab".repeat(32), treeUri = "", name = "Holiday bucket", volumeId = "")

    private fun ui(quick: Int, full: Int, method: CheckMethod = CheckMethod.QUICK) =
        loaded(offer = anOffer(count = quick + full, bytes = 1_000_000_000L).copy(destination = bucket, quickCount = quick, quickFullCount = full), summary = aSummary().copy(destination = bucket))
            .copy(bucket = true, driveName = bucket.name, options = FreeUpOptions(method = method))

    private fun texts(u: FreeUpUi) = FreeUpPages.of(u, US, UTC).blocks.flatMap { b ->
        when (b) {
            is FreeUpBlock.Text -> listOf(b.text)
            is FreeUpBlock.Note -> listOf(b.text)
            else -> emptyList()
        }
    }

    @Test
    fun chooseSaysWhatTheQuickCheckAsksAndWhatItStillReadsBack() {
        val both = texts(ui(quick = 1_200, full = 40))
        assertTrue(
            both.toString(),
            both.contains(
                "Quick check: your cloud is asked for the size and checksum of 1,200 copies. About 1 in 20 of them is read back. If one of those does not match, " +
                    "the Quick check stops and the items still on this phone are checked as a full check does. 40 items have no record the Quick check can use, so they are checked as a full check does.",
            ),
        )
        assertEquals("1 item has no record the Quick check can use, so it is checked as a full check does.", BucketText.quickNote(0, 1, US))
        assertEquals("Quick check: your cloud is asked for the size and checksum of 1 copy, and it is read back too.", BucketText.quickNote(1, 0, US))
        // The full read-back says none of it.
        assertTrue(texts(ui(quick = 0, full = 0, method = CheckMethod.FULL)).none { it.contains("Quick check") })
        assertTrue(texts(ui(quick = 1_200, full = 40, method = CheckMethod.FULL)).none { it.contains("Quick check") })
    }

    @Test
    fun theChoiceHasTwoPlainLabelsAndFullIsFirst() {
        assertEquals(listOf("Full", "Quick"), CheckMethod.entries.map(BucketText::checkMethodLabel))
        assertEquals(CheckMethod.FULL, CheckMethod.entries.first())
        assertEquals("How to check", BucketText.CHECK_METHOD)
        assertEquals("Full: reads every copy back from your cloud.", BucketText.checkMethodBody(CheckMethod.FULL))
        assertEquals("Quick: asks your cloud for each copy's size and checksum, and reads a few back.", BucketText.checkMethodBody(CheckMethod.QUICK))
    }

    @Test
    fun theMovesConfirmNeverSaysAQuickCheckedCopyWasReadBack() {
        val quickOnly = BucketText.readBackLine(3, 0, US, quick = 3)
        assertEquals(
            "3 were checked by the Quick check: your cloud reported each copy with the size and checksum recorded at backup, and this phone's file matched that record. They were not read back.",
            quickOnly,
        )
        assertFalse(quickOnly.contains("Each one was read back"))
        val mixed = BucketText.readBackLine(5, 0, US, quick = 1)
        assertTrue(mixed.startsWith("4 were read back from your cloud in full and matched this phone's file. 1 was checked by the Quick check:"))
        assertTrue(mixed.endsWith("It was not read back."))
        // With none Quick-checked the words are as they were.
        assertEquals(BucketText.readBackLine(3, 1, US), BucketText.readBackLine(3, 1, US, quick = 0))
        assertTrue(BucketText.moveBody(null, 3, 0, US, quick = 2).contains("2 were checked by the Quick check"))
    }

    @Test
    fun freedUpNeverSaysAQuickCheckedCopyWasVerified() {
        val utc = java.time.ZoneOffset.UTC
        val day = 1_799_000_000_000L..1_799_000_000_000L
        val how = "the check compared the size and checksum the cloud reports for the copy. It did not read the copy back."
        val on = BucketText.freedOnlyCopy(day, utc, US).removePrefix("They are in your cloud, verified").substringBefore(".")
        assertEquals("They are in your cloud, checked$on. For 2 of them $how ${BucketText.RECOVERY_CODE}", BucketText.freedOnlyCopy(day, utc, US, quick = 2))
        assertEquals(
            "They were checked in your cloud$on. For 1 of them $how The copy of 1 of them could not be looked at after its move. ${BucketText.RECOVERY_CODE}",
            BucketText.freedOnlyCopy(day, utc, US, notLookedAfter = 1, quick = 1),
        )
        assertTrue(BucketText.freedElsewhere(day, utc, US, quick = 3).startsWith("They were checked in the cloud they were backed up to$on. For 3 of them $how Your backup no longer uses"))
        assertTrue(BucketText.freedRefused(day, FreeUpRefusal.BUCKET_NO_CONSENT, utc, US, quick = 1).startsWith("They were checked in your cloud$on. For 1 of them $how "))
        for (line in listOf(
            BucketText.freedOnlyCopy(day, utc, US, quick = 1), BucketText.freedOnlyCopy(day, utc, US, notLookedAfter = 2, quick = 1),
            BucketText.freedElsewhere(day, utc, US, quick = 1), BucketText.freedRefused(day, FreeUpRefusal.BUCKET_NO_CONSENT, utc, US, quick = 1),
        )) assertFalse(line, line.contains("verified"))
        // With none Quick-checked the words are as they were.
        assertEquals(BucketText.freedOnlyCopy(day, utc, US), BucketText.freedOnlyCopy(day, utc, US, quick = 0))
        assertEquals(BucketText.freedElsewhere(day, utc, US), BucketText.freedElsewhere(day, utc, US, quick = 0))
        // The list counts them from the records: only those of the Quick check's level.
        fun freed(id: Long, level: ReadLevel) = FreeUpRecord(
            "cloud:x/", "s", id, "k$id", "n$id", "DCIM/", "image/jpeg", false, false, 10, 0, 0, "sha", "p$id", false, id, "", FreeUpState.FREED, verifiedAt = day.first, readLevel = level,
        )
        assertEquals(2, FreedList.quick(listOf(freed(1, ReadLevel.QUICK), freed(2, ReadLevel.WHOLE), freed(3, ReadLevel.QUICK), freed(4, ReadLevel.SPOT))))
    }

    @Test
    fun aQuickCheckThatStoppedItselfIsSaidWithTheChecksEnd() {
        val u = ui(quick = 0, full = 0).copy(check = FreeUpCheckState(lastEnd = CheckEnd.DONE, quickDropped = true))
        assertTrue(texts(u).toString(), texts(u).any { it.contains(BucketText.QUICK_DROPPED) })
        assertTrue(texts(ui(quick = 0, full = 0).copy(check = FreeUpCheckState(lastEnd = CheckEnd.DONE))).none { it.contains("Quick check stopped") })
        assertTrue(BucketText.QUICK_DROPPED.contains("did not match this phone's file, or could not be read"))
        // The same words whatever the check's end was, so they promise no read that a stopped check did not make, and they say what
        // is true of every end: the choice, what counts, and what was moved before.
        for (end in listOf(CheckEnd.STOPPED, CheckEnd.DESTINATION_GONE)) {
            val stopped = ui(quick = 0, full = 0).copy(check = FreeUpCheckState(lastEnd = end, quickDropped = true))
            assertTrue(end.name, texts(stopped).any { it.contains(BucketText.QUICK_DROPPED) })
        }
        assertFalse(BucketText.QUICK_DROPPED.contains("Every item was"))
        assertTrue(BucketText.QUICK_DROPPED.contains("How to check is on Full again, and nothing the Quick check passed counts as checked now."))
        assertTrue(BucketText.QUICK_DROPPED.contains("check again if this check did not finish"))
        // A full check spot-checks an item over 32 MiB: no line says every copy is read back in full.
        assertTrue(BucketText.QUICK_DROPPED.contains("Items still on this phone are checked as a full check does"))
        assertFalse((BucketText.QUICK_DROPPED + BucketText.quickNote(1_200, 40, US) + BucketText.quickNote(0, 1, US)).contains("in full"))
        assertTrue(BucketText.QUICK_DROPPED.contains("Items already in Trash were not checked again."))
    }
}

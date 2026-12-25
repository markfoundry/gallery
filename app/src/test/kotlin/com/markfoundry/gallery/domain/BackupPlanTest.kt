package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPlanTest {
    private fun item(id: Long, path: String = "DCIM/Camera/", name: String = "IMG_$id.jpg", size: Long = 1_000, modifiedSec: Long = 100): MediaItem =
        testItem(id, name = name, sizeBytes = size, modifiedSec = modifiedSec).copy(relativePath = path, bucket = path.trimEnd('/').substringAfterLast('/'))

    @Test
    fun theCameraFolderIsTheDefaultChoice() {
        assertEquals(setOf("DCIM/Camera/"), BackupSelection.DEFAULT_ALBUMS)
        val library = listOf(item(1), item(2, "Pictures/Trips/"), item(3, "DCIM/Camera/"))
        assertEquals(listOf(1L, 3L), BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS).map { it.mediaId })
    }

    @Test
    fun theSameNameInTheSameFolderOnTwoVolumesGetsAKeyOfItsOwn() {
        // The library merges the phone and a card: "DCIM/Camera/IMG_1.jpg" can be two files. One ledger row per key would
        // flip between them, and every run would copy the one the row does not describe.
        val library = listOf(item(1, name = "IMG_1.jpg"), item(2, name = "IMG_1.jpg"), item(3))
        val keys = BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS).associate { it.mediaId to it.key }
        assertEquals(3, keys.values.toSet().size)
        assertEquals("a file with a key of its own keeps it", "DCIM/Camera/IMG_3.jpg", keys.getValue(3))
        assertTrue(keys.getValue(1).startsWith("DCIM/Camera/IMG_1.jpg"))
        assertTrue(keys.getValue(2).startsWith("DCIM/Camera/IMG_1.jpg"))
    }

    @Test
    fun aSharedKeyIsTheSameForTheSameFileOnEveryRun() {
        val library = listOf(item(1, name = "IMG_1.jpg"), item(2, name = "IMG_1.jpg"))
        val first = BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS).associate { it.mediaId to it.key }
        val again = BackupSelection.sources(library.reversed(), BackupSelection.DEFAULT_ALBUMS).associate { it.mediaId to it.key }
        assertEquals(first, again)
    }

    @Test
    fun albumsAreMatchedWithoutCaseOrTrailingSlash() {
        val library = listOf(item(1, "DCIM/Camera/"), item(2, "Pictures/Trips/"))
        assertEquals(listOf(1L), BackupSelection.sources(library, setOf("dcim/camera")).map { it.mediaId })
        assertEquals(listOf(1L, 2L), BackupSelection.sources(library, setOf("DCIM/Camera", "pictures/trips/")).map { it.mediaId })
    }

    @Test
    fun theBackupFolderOnThePhoneIsNeverBackedUpIntoItself() {
        val library = listOf(item(1, "DCIM/Camera/"), item(2, "BackupTest/2026/12/"), item(3, "BackupTest/"), item(4, "BackupTestimony/"))
        val all = setOf("DCIM/Camera/", "BackupTest/2026/12/", "BackupTest/", "BackupTestimony/")
        assertEquals(listOf(1L, 4L), BackupSelection.sources(library, all, insideFolder = "BackupTest").map { it.mediaId })
        assertEquals(listOf(1L, 4L), BackupSelection.sources(library, all, insideFolder = "backuptest/").map { it.mediaId })
        assertEquals(listOf(1L, 2L, 3L, 4L), BackupSelection.sources(library, all).map { it.mediaId })
    }

    @Test
    fun aFolderIsInsideAnotherOnlyAtAFolderBoundary() {
        assertTrue(BackupSelection.isInside("BackupTest/2026/12/", "BackupTest"))
        assertTrue(BackupSelection.isInside("BackupTest/", "BackupTest/"))
        assertTrue(BackupSelection.isInside("backuptest/a/", "BackupTest"))
        assertFalse(BackupSelection.isInside("BackupTestimony/", "BackupTest"))
        assertFalse(BackupSelection.isInside("DCIM/BackupTest/", "BackupTest"))
        assertFalse(BackupSelection.isInside("DCIM/Camera/", ""))
    }

    @Test
    fun noChoiceBacksUpNothing() {
        assertTrue(BackupSelection.sources(listOf(item(1)), emptySet()).isEmpty())
    }

    @Test
    fun trashAndFilesFromOtherAppsAreNeverBackedUpEvenInAChosenAlbum() {
        val inTrash = item(1).copy(expiresSec = 1_900_000_000)
        val other = item(3)
        val shared = item(-4)
        val picked = BackupSelection.sources(listOf(inTrash, other, shared), setOf("DCIM/Camera/"))
        assertEquals(listOf(3L), picked.map { it.mediaId })
    }

    @Test
    fun aSourceCarriesWhatTheLedgerAndTheLayoutNeed() {
        val s = BackupSelection.sources(listOf(item(5, name = "IMG_5.jpg", size = 777, modifiedSec = 42)), setOf("DCIM/Camera/")).single()
        assertEquals("DCIM/Camera/IMG_5.jpg", s.key)
        assertEquals("IMG_5.jpg", s.name)
        assertEquals("DCIM/Camera/", s.relativePath)
        assertEquals(777L, s.sizeBytes)
        assertEquals(42_000L, s.modifiedMs)
        assertEquals("image/jpeg", s.mime)
    }

    @Test
    fun theDateFallsBackFromTakenToModifiedToAdded() {
        val taken = item(1).copy(takenMs = 5_000_000, modifiedSec = 9, addedSec = 7)
        val modified = item(2).copy(takenMs = 0, modifiedSec = 9, addedSec = 7)
        val added = item(3).copy(takenMs = 0, modifiedSec = 0, addedSec = 7)
        val none = item(4).copy(takenMs = 0, modifiedSec = 0, addedSec = 0)
        val got = BackupSelection.sources(listOf(taken, modified, added, none), setOf("DCIM/Camera/")).map { it.dateMs }
        assertEquals(listOf(5_000_000L, 9_000L, 7_000L, 0L), got)
    }

    // ---- what is still to do

    private fun src(key: String, size: Long = 1_000, modified: Long = 100_000) =
        BackupSource(key, key.substringAfterLast('/'), key.substringBeforeLast('/', "") + "/", size, modified, modified, 1, "image/jpeg")

    private fun record(key: String, size: Long = 1_000, modified: Long = 100_000) = BackupRecord(key, size, modified, "2026/12/" + key.substringAfterLast('/'), 5)

    @Test
    fun everythingIsPendingWithAnEmptyLedger() {
        val plan = BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg", size = 500)), emptyMap())
        assertEquals(2, plan.pending.size)
        assertEquals(1_500L, plan.pendingBytes)
        assertEquals(0, plan.done)
    }

    @Test
    fun aFileInTheLedgerWithTheSameSizeAndTimeIsDone() {
        val ledger = mapOf("a/1.jpg" to record("a/1.jpg"))
        val plan = BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg")), ledger)
        assertEquals(listOf("a/2.jpg"), plan.pending.map { it.key })
        assertEquals(1, plan.done)
    }

    @Test
    fun aFileChangedSinceItWasBackedUpIsPendingAgain() {
        val ledger = mapOf("a/1.jpg" to record("a/1.jpg"), "a/2.jpg" to record("a/2.jpg"))
        val plan = BackupPlanner.plan(listOf(src("a/1.jpg", size = 2_000), src("a/2.jpg", modified = 200_000)), ledger)
        // a/2.jpg carries the later date, so it comes first.
        assertEquals(listOf("a/2.jpg", "a/1.jpg"), plan.pending.map { it.key })
    }

    @Test
    fun pendingFilesComeNewestFirst() {
        val a = src("a/old.jpg").copy(dateMs = 1_000)
        val b = src("a/new.jpg").copy(dateMs = 9_000)
        val c = src("a/mid.jpg").copy(dateMs = 5_000)
        assertEquals(listOf("a/new.jpg", "a/mid.jpg", "a/old.jpg"), BackupPlanner.plan(listOf(a, b, c), emptyMap()).pending.map { it.key })
    }

    // ---- the free space check

    @Test
    fun enoughSpaceIsAllowed() {
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = 1_000, free = 10_000_000_000))
    }

    @Test
    fun notEnoughSpaceIsRefusedWithBothNumbers() {
        val r = BackupSpace.check(needed = 5_000_000_000, free = 1_000_000_000) as BackupSpace.Refused
        assertEquals(5_000_000_000, r.needed)
        assertEquals(1_000_000_000, r.free)
    }

    @Test
    fun theReserveCountsAgainstTheFreeSpace() {
        // Exactly the free space is not enough: the drive keeps a little for itself.
        assertTrue(BackupSpace.check(needed = 1_000_000, free = 1_000_000) is BackupSpace.Refused)
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = 1_000_000, free = 1_000_000 + BackupSpace.RESERVE_BYTES))
    }

    @Test
    fun anUnknownFreeSpaceDoesNotStopTheRun() {
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = Long.MAX_VALUE / 2, free = null))
    }

    @Test
    fun nothingToCopyNeedsNoSpace() {
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = 0, free = 0))
    }

    // ---- the words

    @Test
    fun lastBackupReadsLikeADate() {
        val run = BackupRun(finishedMs = 1_798_106_400_000L, copied = 312, bytes = 1_400_000_000, failed = 0, complete = true)
        assertEquals("Last backup: 24 Dec 2026, 312 files, 1.4 GB", BackupText.lastBackup(run, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun aRunThatFoundNothingNewSaysSo() {
        val run = BackupRun(finishedMs = 1_798_106_400_000L, copied = 0, bytes = 0, failed = 0, complete = true)
        assertEquals("Last backup: 24 Dec 2026, nothing new", BackupText.lastBackup(run, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun oneFileIsNotPlural() {
        val run = BackupRun(finishedMs = 1_798_106_400_000L, copied = 1, bytes = 4_200_000, failed = 0, complete = true)
        assertEquals("Last backup: 24 Dec 2026, 1 file, 4.2 MB", BackupText.lastBackup(run, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun noRunYetSaysNotBackedUpYet() {
        assertEquals("No backup yet", BackupText.lastBackup(null, java.time.ZoneId.of("UTC"), Locale.US))
    }

    @Test
    fun theNotBackedUpCount() {
        assertEquals("Not backed up yet: 214", BackupText.notBackedUp(214, Locale.US))
        assertEquals("Not backed up yet: 12,214", BackupText.notBackedUp(12_214, Locale.US))
        assertEquals("Everything is backed up", BackupText.notBackedUp(0, Locale.US))
    }

    @Test
    fun aRunStoppedPartWayIsNotCalledComplete() {
        assertFalse(BackupRun(finishedMs = 1, copied = 3, bytes = 9, failed = 0, complete = false).complete)
    }

    // ---- what the drive and the ledger remember

    @Test
    fun aRecordedCopyThatIsNotOnTheDriveAnymoreIsPendingAgain() {
        val a = src("a/1.jpg")
        val b = src("a/2.jpg")
        val ledger = mapOf(a.key to record(a.key), b.key to record(b.key))
        val plan = BackupPlanner.plan(listOf(a, b), ledger, isOnDrive = { it.key != b.key })
        assertEquals(listOf(b.key), plan.pending.map { it.key })
        assertEquals(1, plan.done)
        assertEquals(1, plan.missing)
    }

    @Test
    fun theDriveIsOnlyAskedAboutFilesTheLedgerCallsDone() {
        val asked = mutableListOf<String>()
        BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg", size = 5)), mapOf("a/2.jpg" to record("a/2.jpg", size = 4)), isOnDrive = { asked += it.key; true })
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aFileTheDriveRefusedIsLeftOutUntilItChanges() {
        val big = src("a/big.mp4", size = 5_000_000_000)
        val skip = BackupSkip(big.key, big.sizeBytes, big.modifiedMs, BackupSkip.TOO_BIG, 9)
        val plan = BackupPlanner.plan(listOf(big), emptyMap(), skipped = mapOf(big.key to skip))
        assertTrue(plan.pending.isEmpty())
        assertEquals(1, plan.skipped)
        val edited = big.copy(modifiedMs = big.modifiedMs + 5_000)
        assertEquals(1, BackupPlanner.plan(listOf(edited), emptyMap(), skipped = mapOf(big.key to skip)).pending.size)
        val grown = big.copy(sizeBytes = big.sizeBytes + 1)
        assertEquals(1, BackupPlanner.plan(listOf(grown), emptyMap(), skipped = mapOf(big.key to skip)).pending.size)
    }

    @Test
    fun theSourceKnowsItIsUntypedSoItIsReadFromTheRightTable() {
        val untyped = item(7).copy(untyped = true)
        assertTrue(BackupSelection.sources(listOf(untyped), setOf("DCIM/Camera/")).single().untyped)
        assertFalse(BackupSelection.sources(listOf(item(8)), setOf("DCIM/Camera/")).single().untyped)
    }
}

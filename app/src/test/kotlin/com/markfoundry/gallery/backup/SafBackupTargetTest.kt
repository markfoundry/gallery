package com.markfoundry.gallery.backup

import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.DriveEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.TargetEntry
import com.markfoundry.sealedbucket.backup.TargetFile
import com.markfoundry.sealedbucket.backup.TargetFileTooBig
import com.markfoundry.sealedbucket.backup.TargetFull
import com.markfoundry.sealedbucket.backup.TargetReadOnly
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupLayout
import java.io.IOException
import java.time.ZoneId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SafBackupTarget] against a provider in memory: what it writes, where, and how each failure is told apart. */
open class SafBackupTargetTest {
    /** The engine these cases run on: each runs on both. */
    internal open val on = DriveEngine.KOTLIN

    private val provider = FakeDocumentProvider()
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3A"
    private val ledger = MemoryLedger()
    private val phone = MemoryPhone()
    private val utc = ZoneId.of("UTC")

    private fun target(free: Long? = null, treeUri: String = tree) = SafBackupTarget(provider, treeUri, "root") { free }

    private fun write(t: BackupTarget, dir: List<String>, name: String, bytes: ByteArray): TargetFile {
        val file = t.startFile(dir, BackupLayout.tempName(name))
        file.output.write(bytes)
        file.finish()
        return file
    }

    /** An entry known by its name only (a file the engine has not listed): the target finds it by looking. */
    private fun named(name: String) = TargetEntry(name, 0, 0, false)

    private fun engine(t: BackupTarget) = on.of(t, ledger, phone, BackupArrangement.BY_DATE, utc) { 1_800_000_000_000L }

    // ---- where the copies go

    @Test
    fun copiesGoIntoAFolderOfTheirOwnThatTheLibraryScannerSkips() {
        val t = target()
        val r = engine(t).run(listOf(phone.add(1), phone.add(2)))
        assertEquals(2, r.copied)
        assertEquals(
            listOf("Photos backup/.nomedia", "Photos backup/2026/12/IMG_1.jpg", "Photos backup/2026/12/IMG_2.jpg"),
            provider.files(),
        )
        assertEquals("nothing is left under a temporary name", 0, provider.files().count { BackupLayout.isTemp(it) })
    }

    @Test
    fun theNoMediaFileIsMadeOnceHoweverManyFilesGoThere() {
        val t = target()
        engine(t).run((1L..4L).map { phone.add(it) })
        assertEquals(1, provider.created.count { it == BackupLayout.NOMEDIA })
        engine(target()).run(listOf(phone.add(5)))
        assertEquals("a second run sees the one that is there", 1, provider.nodes.values.count { it.name == BackupLayout.NOMEDIA })
    }

    @Test
    fun aBackupFolderThatIsThereAlreadyIsUsedWhateverItsCase() {
        provider.put("photos backup/.nomedia")
        engine(target()).run(listOf(phone.add(1)))
        assertEquals(listOf("photos backup/.nomedia", "photos backup/2026/12/IMG_1.jpg"), provider.files())
    }

    @Test
    fun aNoMediaFileInAnotherCaseIsTheOneThatIsThere() {
        provider.put("Photos backup/.NoMedia")
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(1, r.copied)
        assertEquals("no second one is made", 0, provider.created.count { it.equals(BackupLayout.NOMEDIA, ignoreCase = true) })
    }

    @Test
    fun aNoMediaFileTheProviderNamesDifferentlyDoesNotKeepTheCopiesOutOfTheLibrary() {
        provider.namesOnCreate = mapOf(BackupLayout.NOMEDIA to ".nomedia.txt")
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(0, r.copied)
        assertEquals(1, r.failed)
        assertTrue("the odd file is not left behind", provider.files().none { it.contains("nomedia") })
        assertTrue(provider.files().none { it.endsWith("IMG_1.jpg") })
    }

    @Test
    fun aFolderTheProviderNamesDifferentlyIsNotUsed() {
        provider.namesOnCreate = mapOf("2026" to "2026 (7)")
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(0, r.copied)
        assertEquals(1, r.failed)
        assertTrue(provider.files().none { it.endsWith("IMG_1.jpg") })
        assertTrue("the folder it made is removed", provider.nodes.values.none { it.dir && it.name.startsWith("2026") })
    }

    @Test
    fun aDriveThatMayNotHoldTheNoMediaFileCannotBeBackedUpToWhereTheScannerReads() {
        provider.refuseCreateOf = setOf(BackupLayout.NOMEDIA)
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(0, r.copied)
        assertEquals(1, r.failed)
        assertTrue(provider.files().none { it.endsWith("IMG_1.jpg") })
    }

    @Test
    fun aProviderThatIsNotTheStorageOneNeedsNoNoMediaFile() {
        provider.refuseCreateOf = setOf(BackupLayout.NOMEDIA)
        val r = engine(target(treeUri = "content://com.example.cloud.documents/tree/root")).run(listOf(phone.add(1)))
        assertEquals(1, r.copied)
    }

    @Test
    fun listingAFolderThatIsNotThereIsEmptyAndMakesNothing() {
        assertTrue(target().list(listOf("2026", "12")).isEmpty())
        assertTrue(provider.nodes.size == 1)
    }

    @Test
    fun aFileWithAFolderNamesNameGetsOneNumberedFolderNotANewOneEachRun() {
        provider.put("Photos backup/2026", ByteArray(3))
        engine(target()).run(listOf(phone.add(1)))
        engine(target()).run(listOf(phone.add(2)))
        engine(target()).run(listOf(phone.add(3)))
        assertEquals(
            listOf("Photos backup/2026", "Photos backup/2026 (1)/12/IMG_1.jpg", "Photos backup/2026 (1)/12/IMG_2.jpg", "Photos backup/2026 (1)/12/IMG_3.jpg"),
            provider.files().filterNot { it.endsWith(".nomedia") },
        )
        assertEquals(1, provider.nodes.values.count { it.dir && it.name.startsWith("2026") })
    }

    // ---- the copy is checked and moved into place

    @Test
    fun theCopyIsReadBackFromTheDrive() {
        val t = target()
        val file = write(t, listOf("2026", "12"), "IMG_1.jpg", byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBack()!!.readBytes())
        file.commit("IMG_1.jpg", 0)
        assertNotNull(provider.node("Photos backup/2026/12/IMG_1.jpg"))
        assertNull(provider.node("Photos backup/2026/12/IMG_1.jpg.photos-part"))
    }

    @Test
    fun aCopyTheDriveCorruptsIsNotAccepted() {
        provider.corruptNames = setOf("IMG_1.jpg" + BackupLayout.TEMP_SUFFIX)
        val r = engine(target()).run(listOf(phone.add(1, size = 5_000)))
        assertEquals(1, r.failed)
        assertTrue(provider.files().none { it.endsWith("IMG_1.jpg") })
    }

    @Test
    fun aFailedSyncFailsTheFileAndTheLedgerDoesNotHearOfIt() {
        provider.syncError = "fsync failed: EIO (I/O error)"
        val a = phone.add(1)
        val t = target()
        val r = engine(t).run(listOf(a))
        assertEquals(1, r.failed)
        assertNull(ledger.records(t.id)[a.key])
        assertTrue(provider.files().none { it.endsWith("IMG_1.jpg") })
    }

    @Test
    fun aSyncThatIsNotSupportedByTheStreamIsNotAFailedWrite() {
        assertTrue(Syncing.unsupported("sync failed: EINVAL (Invalid argument)"))
        assertFalse(Syncing.unsupported("sync failed: EIO (I/O error)"))
        assertFalse(Syncing.unsupported(null))
    }

    @Test
    fun aRenameThatTheDriveChangesIsRefusedAndTheCopyRemovedNotKept() {
        provider.put("Photos backup/2026/12/IMG_1.jpg", ByteArray(2))
        provider.autoRename = true
        val t = target()
        val file = write(t, listOf("2026", "12"), "IMG_1.jpg", ByteArray(10))
        val e = assertThrows(IOException::class.java) { file.commit("IMG_1.jpg", 0) }
        assertTrue(e.message.orEmpty(), "instead of" in e.message.orEmpty())
        assertEquals(listOf("Photos backup/.nomedia", "Photos backup/2026/12/IMG_1.jpg"), provider.files())
    }

    // ---- a provider that cannot rename

    @Test
    fun aProviderThatCannotRenameGetsASecondCopyThatIsCheckedBeforeTheFirstGoes() {
        provider.renameSupported = false
        val r = engine(target()).run(listOf(phone.add(1, size = 4_000)))
        assertEquals(1, r.copied)
        assertEquals(listOf("Photos backup/.nomedia", "Photos backup/2026/12/IMG_1.jpg"), provider.files())
        assertArrayEquals(phone.content(1), provider.node("Photos backup/2026/12/IMG_1.jpg")!!.bytes)
    }

    @Test
    fun aSecondCopyIsNeverWrittenIntoAFileThatIsNotEmpty() {
        // A provider that hands back the document that is there instead of a new one: "wt" would cut the user's file to zero.
        provider.renameSupported = false
        val t = target()
        val file = write(t, listOf("2026", "12"), "IMG_1.jpg", ByteArray(40) { 1 })
        val users = provider.put("Photos backup/2026/12/IMG_1.jpg", ByteArray(500) { 9 })
        provider.returnsExistingOnCreate = true
        assertThrows(IOException::class.java) { file.commit("IMG_1.jpg", 0) }
        assertEquals("the file that was there is untouched", 500, users.bytes.size)
        assertTrue(provider.nodes.containsKey(users.id))
    }

    @Test
    fun aSecondCopyTheProviderNamesDifferentlyIsRemovedAndNothingIsWrittenToIt() {
        provider.renameSupported = false
        provider.namesOnCreate = mapOf("IMG_1.jpg" to "IMG_1.jpg.bin")
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(1, r.failed)
        assertEquals(listOf("Photos backup/.nomedia"), provider.files())
    }

    @Test
    fun aProviderThatFailsOddlyWhileTheSecondCopyIsBeingMadeFailsThatFileAndLeavesNoEmptyOne() {
        provider.renameSupported = false
        provider.openWriteThrows = IllegalStateException("provider hiccup")
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(1, r.failed)
        assertEquals(listOf("Photos backup/.nomedia"), provider.files())
        provider.openWriteThrows = null
        provider.openReadOfPhotosThrows = SecurityException("revoked")
        val again = engine(target()).run(listOf(phone.add(1)))
        assertEquals("a grant taken back mid-copy is a drive that is gone", BackupEnd.Unavailable, again.end)
        assertEquals(listOf("Photos backup/.nomedia"), provider.files())
    }

    @Test
    fun aSecondCopyThatDoesNotMatchIsDeletedSoNoShortFileKeepsAPhotosName() {
        provider.renameSupported = false
        provider.corruptNames = setOf("IMG_1.jpg")
        val a = phone.add(1, size = 4_000)
        val r = engine(target()).run(listOf(a))
        assertEquals(1, r.failed)
        assertEquals(0, r.copied)
        assertEquals(listOf("Photos backup/.nomedia"), provider.files())
        assertNull(ledger.records(target().id)[a.key])
    }

    @Test
    fun aProviderThatSaysItCanRenameButFailsGetsNoSecondCopy() {
        provider.renameReturnsNull = true
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(1, r.failed)
        assertTrue("no document was made under the real name", provider.created.none { it == "IMG_1.jpg" })
        assertEquals(listOf("Photos backup/.nomedia"), provider.files())
    }

    @Test
    fun aRenameThatThrowsFailsThisFileWhileTheDriveAnswersAndEndsTheRunWhenItDoesNot() {
        provider.renameThrows = IllegalStateException("provider hiccup")
        val a = phone.add(1)
        val b = phone.add(2, dateMs = a.dateMs - 1_000)
        val r = engine(target()).run(listOf(a, b))
        assertEquals(2, r.failed)
        assertEquals(BackupEnd.Complete, r.end)
        provider.renameThrows = null
        val file = write(target(), listOf("x"), "a.jpg", ByteArray(3))
        provider.renameThrows = IllegalStateException("gone")
        provider.online = false
        assertThrows(TargetUnavailable::class.java) { file.commit("a.jpg", 0) }
    }

    @Test
    fun aCopyAlreadyThereCanBeReadAndANameThatIsNotThereCannot() {
        val t = target()
        engine(t).run(listOf(phone.add(1)))
        assertArrayEquals(phone.content(1), t.open(listOf("2026", "12"), named("IMG_1.jpg"))!!.use { it.readBytes() })
        assertNull(t.open(listOf("2026", "12"), named("IMG_9.jpg")))
        assertNull(t.open(listOf("2027"), named("IMG_1.jpg")))
    }

    @Test
    fun theLedgerLostOnACardTheSameFileIsComparedAndNotCopiedAgain() {
        val t = target()
        engine(t).run(listOf(phone.add(1)))
        ledger.clear(t.id)
        val r = engine(target()).run(listOf(phone.add(1)))
        assertEquals(1, r.alreadyThere)
        assertEquals(0, r.copied)
        assertEquals(2, provider.files().size)
    }

    @Test
    fun aLostLedgerListsEachFolderOnceNotOncePerFile() {
        // Reinstall, a new phone or a ledger that was damaged: every file is a check job, and each is read from the drive.
        // A listing per file would be n * n rows over binder for n files in one folder.
        val files = (1L..40L).map { phone.add(it) }
        engine(target()).run(files)
        ledger.clear(target().id)
        val before = provider.childrenCalls
        val r = engine(target()).run(files)
        assertEquals(40, r.alreadyThere)
        assertEquals(0, r.copied)
        val listings = provider.childrenCalls - before
        assertTrue("$listings listings for 40 files", listings <= 6)
    }

    @Test
    fun aMixedRunOfNewAndAlreadyThereFilesStillListsEachFolderOnce() {
        val old = (1L..10L).map { phone.add(it) }
        engine(target()).run(old)
        ledger.clear(target().id)
        val fresh = (11L..20L).map { phone.add(it) }
        val before = provider.childrenCalls
        val r = engine(target()).run(old + fresh)
        assertEquals(10, r.alreadyThere)
        assertEquals(10, r.copied)
        val listings = provider.childrenCalls - before
        assertTrue("$listings listings", listings <= 8)
    }

    @Test
    fun anEntryThatWasListedIsOpenedByItsDocumentIdEvenWhenItsNameHasMovedOn() {
        val t = target()
        engine(t).run(listOf(phone.add(1)))
        val entry = t.list(listOf("2026", "12")).single()
        val before = provider.childrenCalls
        assertArrayEquals(phone.content(1), t.open(listOf("2026", "12"), entry)!!.use { it.readBytes() })
        assertEquals("no listing to open a listed entry", before, provider.childrenCalls)
        // An entry the drive no longer has (taken out meanwhile) is simply not there.
        provider.nodes.values.removeAll { it.name == "IMG_1.jpg" }
        assertNull(t.open(listOf("2026", "12"), entry))
    }

    @Test
    fun rowsOfTheFirstBuildCopyOnceMoreIntoTheBackupFolderAndTouchNothingTheyLeftBehind() {
        // The first build stored paths relative to the picked folder and wrote there; this one writes under "Photos backup".
        val a = phone.add(1)
        val t = target()
        ledger.record(t.id, com.markfoundry.sealedbucket.domain.BackupRecord(a.key, a.sizeBytes, a.modifiedMs, "2026/12/IMG_1.jpg", 1))
        val old = provider.put("2026/12/IMG_1.jpg", phone.content(1))
        val first = engine(target()).run(listOf(a))
        assertEquals("the copy is missing where the row says, so it is made again", 1, first.copied)
        assertEquals(listOf("2026/12/IMG_1.jpg", "Photos backup/.nomedia", "Photos backup/2026/12/IMG_1.jpg"), provider.files())
        assertArrayEquals("the old copy is not touched", phone.content(1), old.bytes)
        assertEquals("the row now points into the backup folder", "2026/12/IMG_1.jpg", ledger.records(t.id).getValue(a.key).destPath)
        phone.opens.clear()
        val second = engine(target()).run(listOf(a))
        assertEquals(0, second.copied + second.alreadyThere)
        assertTrue(phone.opens.isEmpty())
    }

    // ---- failures told apart

    @Test
    fun aFileTooBigForTheDriveIsTold() {
        provider.writeError = "write failed: EFBIG (File too large)"
        val t = target()
        val file = t.startFile(listOf("2026"), "big" + BackupLayout.TEMP_SUFFIX)
        assertThrows(TargetFileTooBig::class.java) { file.output.write(ByteArray(10)) }
    }

    @Test
    fun aFullDriveAndAWriteProtectedOneAreTold() {
        val t = target()
        provider.writeError = "write failed: ENOSPC (No space left on device)"
        assertThrows(TargetFull::class.java) { t.startFile(listOf("a"), "x.photos-part").output.write(ByteArray(1)) }
        provider.writeError = "open failed: EROFS (Read-only file system)"
        assertThrows(TargetReadOnly::class.java) { t.startFile(listOf("b"), "y.photos-part").output.write(ByteArray(1)) }
    }

    @Test
    fun aWriteProtectedCardEndsTheRunAsReadOnlyBeforeAnythingIsTried() {
        provider.readOnly = true
        val r = engine(target()).run((1L..5L).map { phone.add(it) })
        assertEquals(BackupEnd.ReadOnly, r.end)
        assertEquals(0, r.failed)
        assertEquals("not one folder or file was asked for", emptyList<String>(), provider.created)
        assertTrue(phone.opens.isEmpty())
    }

    @Test
    fun aCardThatSaysItTakesFilesButIsWriteProtectedEndsReadOnlyAtTheFirstFile() {
        // The folders were made before the card was locked; the provider does not check, so a file is the first thing refused.
        provider.put("Photos backup/.nomedia")
        provider.put("Photos backup/2026/12/")
        provider.readOnly = true
        provider.flagsLie = true
        val r = engine(target()).run((1L..5L).map { phone.add(it) })
        assertEquals(BackupEnd.ReadOnly, r.end)
        assertEquals(0, r.failed)
        assertEquals("the first file ends it, the others are not tried", 1, phone.opens.size)
    }

    @Test
    fun aWriteProtectedCardWithNothingToCopyIsNotAnError() {
        val t = target()
        val files = listOf(phone.add(1))
        engine(t).run(files)
        provider.readOnly = true
        assertEquals(BackupEnd.Complete, engine(target()).run(files).end)
    }

    @Test
    fun theWordsOfAFailureTellWhatWentWrong() {
        // Over binder only the message of an exception travels, and the external storage provider puts the errno in it.
        provider.createThrows = IllegalStateException("Failed to touch /storage/1234-ABCD/x: java.io.IOException: Read-only file system")
        assertThrows(TargetReadOnly::class.java) { target().startFile(listOf("a"), "x.photos-part") }
        provider.createThrows = IllegalStateException("Failed to touch /storage/1234-ABCD/x: java.io.IOException: No space left on device")
        assertThrows(TargetFull::class.java) { target().startFile(listOf("a"), "x.photos-part") }
        provider.createThrows = IllegalStateException("Failed to touch /storage/1234-ABCD/x: java.io.IOException: File too large")
        assertThrows(TargetFileTooBig::class.java) { target().startFile(listOf("a"), "x.photos-part") }
    }

    @Test
    fun aSecondCopyThatIsAskedToStopLeavesNothingBehindAndTheRunEndsStopped() {
        // A provider that cannot rename gets the finished file copied under its name; a stop in the middle of that copy ends
        // it at the next chunk, and neither the second copy nor the temporary one is left.
        provider.renameSupported = false
        val big = phone.add(1, size = 700_000)
        val stopWhileCopying = BackupControl(stop = { BackupLayout.fileName("IMG_1.jpg") in provider.created })
        val r = engine(target()).run(listOf(big), stopWhileCopying)
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(0, r.copied)
        assertEquals(0, r.failed)
        assertTrue("nothing is recorded", ledger.records(target().id).isEmpty())
        assertEquals("no photo, no partial file", listOf("Photos backup/.nomedia"), provider.files())
    }

    @Test
    fun aProviderThatIsNotTheStorageOneIsNotJudgedByItsFlags() {
        provider.readOnly = true
        target(treeUri = "content://com.example.cloud.documents/tree/root").preflight()
    }

    @Test
    fun aProviderThatStillAnswersButFailsOddlyFailsOnlyThisFile() {
        for (oddity in listOf(UnsupportedOperationException("no"), NullPointerException("npe"), IllegalArgumentException("bad id"), IllegalStateException("crash"))) {
            provider.createThrows = oddity
            val e = assertThrows(IOException::class.java) { target().startFile(listOf("a"), "x.photos-part") }
            assertFalse("${oddity.javaClass.simpleName} is not an unplugged drive", e is TargetUnavailable)
            assertFalse(e is TargetFull)
        }
    }

    @Test
    fun aProviderThatStopsAnsweringIsAnUnpluggedDriveWhateverItThrows() {
        provider.online = false
        provider.createThrows = UnsupportedOperationException("gone")
        assertThrows(TargetUnavailable::class.java) { target().startFile(listOf("a"), "x.photos-part") }
        provider.createThrows = SecurityException("revoked")
        assertThrows(TargetUnavailable::class.java) { target().startFile(listOf("a"), "x.photos-part") }
    }

    @Test
    fun aGrantTakenBackIsAnUnavailableDriveEvenWhileItAnswers() {
        provider.createThrows = SecurityException("revoked")
        assertThrows(TargetUnavailable::class.java) { target().startFile(listOf("a"), "x.photos-part") }
    }

    @Test
    fun onlyTemporaryFilesCanBeDeletedThroughTheTarget() {
        val t = target()
        engine(t).run(listOf(phone.add(1)))
        assertFalse(t.delete(listOf("2026", "12"), "IMG_1.jpg"))
        assertNotNull(provider.node("Photos backup/2026/12/IMG_1.jpg"))
        provider.put("Photos backup/2026/12/old.jpg.photos-part", ByteArray(2))
        assertTrue(t.delete(listOf("2026", "12"), "old.jpg.photos-part"))
    }

    @Test
    fun theLedgerIsCheckedAgainstTheProviderWithOneListingPerFolder() {
        val t = target()
        val files = (1L..5L).map { phone.add(it) }
        engine(t).run(files)
        val before = provider.childrenCalls
        val again = target()
        assertEquals(0, engine(again).run(files).copied)
        // root, Photos backup, 2026, 12 to find the folder once: no listing per file.
        assertTrue("${provider.childrenCalls - before} listings", provider.childrenCalls - before <= 5)
    }
}

class SafBackupTargetRustTest : SafBackupTargetTest() {
    override val on = DriveEngine.RUST
}

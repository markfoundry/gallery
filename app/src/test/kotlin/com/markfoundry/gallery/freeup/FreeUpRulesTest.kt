package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.domain.BackupRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of what is offered (design 2.1, 1.7, 8.1), each one against the behaviour it replaces. */
class FreeUpRulesTest {
    private val clock = FakeClock()

    @Test
    fun longReadsRunOnlyInTheForegroundAndAreTriedAFewTimesInAllThenSaid() {
        val tries = FreeUpLimits.LONG_READ_TRIES
        assertEquals(listOf(true, true, true, false), (0..tries).map { FreeUpRules.longReadsNow(foreground = true, attempts = it) })
        assertFalse(FreeUpRules.longReadsNow(foreground = false, attempts = 0))
        // In the background with some left: run again while a later run could still read them, then end and say so.
        assertEquals(listOf(true, true, false), (0 until tries).map { FreeUpRules.retryForLongReads(waiting = 2, foreground = false, attempts = it) })
        assertFalse(FreeUpRules.retryForLongReads(waiting = 2, foreground = true, attempts = 0)) // a foreground run that left some cannot do better
        assertFalse(FreeUpRules.retryForLongReads(waiting = 0, foreground = false, attempts = 0))
    }

    @Test
    fun aRecordThatDoesNotSayHowFarItsCopyWasReadIsNeverValid() {
        val dest = FakeCopies.DEST
        // Built with no level, as a caller that leaves it out would: never trusted, whatever the choices.
        val r = FreeUpRecord(dest.target, dest.stamp, 1, "k1", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "d", false, 1, "", FreeUpState.VERIFIED, verifiedAt = clock.t - 1)
        assertEquals(ReadLevel.NONE, r.readLevel)
        assertFalse(FreeUpRules.isValid(r, dest, clock.t, inFull = false))
        assertTrue(FreeUpRules.isValid(r.copy(readLevel = ReadLevel.WHOLE), dest, clock.t, inFull = true))
    }

    @Test
    fun aMovesPlanIsTheOfferWithItsGroupsAndReadsAsFarAsTheKeptChoicesAsk() {
        val lib = FakeLibrary(clock)
        val offer = listOf(candidate(lib.add(1)), candidate(lib.add(2), group = "pair").copy(groupSize = 2), candidate(lib.add(3), group = "pair").copy(groupSize = 2))
        val plain = FreeUpRules.movePlan(FreeUpOptions(), offer)
        assertEquals(mapOf(1L to 1, 2L to 2, 3L to 2), plain.offered)
        assertFalse(plain.inFull)
        assertTrue(FreeUpRules.movePlan(FreeUpOptions(checkVideosInFull = true), offer).inFull)
    }
    private val lib = FakeLibrary(clock)
    private val config = BackupConfig(treeUri = FakeCopies.TREE, destName = "Stick")
    private val dest = FakeCopies.DEST
    private val day = FakeClock.DAY

    /** The phone restarted a day ago: every copy of the ledger (written 100 days ago) was written before it. */
    private val settled = FakeClock.NOW - day

    private fun ledgerOf(vararg items: MediaItem): Map<String, BackupRecord> = items.associate { backedUp(it).second.let { r -> r.key to r } }

    private fun offer(
        items: List<MediaItem> = lib.items(),
        ledger: Map<String, BackupRecord> = ledgerOf(*items.toTypedArray()),
        facts: FreeUpFacts = FreeUpFacts(copiesSettledBeforeMs = settled, volumes = items.associate { it.id to "external_primary" }),
        options: FreeUpOptions = FreeUpOptions(),
        records: Map<Long, FreeUpRecord> = emptyMap(),
    ) = FreeUpRules.offer(items, config, dest, ledger, records, facts, options, clock.t)

    @Test
    fun anOldBackedUpPhotoIsOfferedAndNothingElseIsCounted() {
        lib.add(1)
        val o = offer()
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertTrue(o.kept.isEmpty())
        assertEquals(1, o.backedUp)
    }

    @Test
    fun takenAndAddedMustBothBeOlderThanTheAge() {
        lib.add(1, takenMs = clock.t - 400 * day, addedSec = (clock.t - 2 * day) / 1000) // an old photo received two days ago
        lib.add(2, takenMs = clock.t - 5 * day, addedSec = (clock.t - 300 * day) / 1000)
        lib.add(3, takenMs = 0, modifiedSec = 0, addedSec = 0) // no date at all
        lib.add(4)
        val o = offer()
        assertEquals(listOf(4L), o.candidates.map { it.item.id })
        assertEquals(3, o.kept[KeptReason.RECENT])
    }

    @Test
    fun theAgeIsNeverUnderSevenDays() {
        lib.add(1, takenMs = clock.t - 3 * day, addedSec = (clock.t - 3 * day) / 1000, modifiedSec = (clock.t - 3 * day) / 1000)
        lib.add(2, takenMs = clock.t - 8 * day, addedSec = (clock.t - 8 * day) / 1000, modifiedSec = (clock.t - 8 * day) / 1000)
        val o = offer(options = FreeUpOptions(ageDays = 1))
        assertEquals(listOf(2L), o.candidates.map { it.item.id })
        assertEquals(7, FreeUpOptions(ageDays = 0).effectiveAgeDays)
    }

    @Test
    fun aPhotoChangedInTheLastDayStays() {
        lib.add(1, modifiedSec = (clock.t - 3_600_000) / 1000)
        lib.add(2)
        assertEquals(listOf(2L), offer().candidates.map { it.item.id })
        assertEquals(1, offer().kept[KeptReason.CHANGED_TODAY])
    }

    @Test
    fun onlyAPhotoTheLedgerHasAsItIsNowIsOffered() {
        val a = lib.add(1)
        val b = lib.add(2)
        val edited = backedUp(b).second.copy(sizeBytes = b.sizeBytes + 1)
        val o = offer(ledger = mapOf(backedUp(a).second.let { it.key to it }, edited.key to edited))
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertEquals(1, o.kept[KeptReason.NOT_BACKED_UP_AS_NOW])
        assertEquals(1, o.backedUp)
    }

    @Test
    fun aFavouriteStaysUnlessIncluded() {
        lib.add(1, favorite = true)
        assertTrue(offer().candidates.isEmpty())
        assertEquals(1, offer().kept[KeptReason.FAVOURITE])
        assertEquals(listOf(1L), offer(options = FreeUpOptions(includeFavourites = true)).candidates.map { it.item.id })
    }

    @Test
    fun aPrivateFolderStaysEvenWhileRevealedUnlessIncluded() {
        lib.add(1, folder = "DCIM/Camera/")
        val facts = FreeUpFacts(copiesSettledBeforeMs = settled, privateFolders = setOf("DCIM/Camera/"), volumes = mapOf(1L to "external_primary"))
        assertEquals(1, offer(facts = facts).kept[KeptReason.PRIVATE_FOLDER])
        assertEquals(1, offer(facts = facts, options = FreeUpOptions(includePrivate = true)).candidates.size)
    }

    @Test
    fun idKeyedDataAlwaysStaysAndAStoreThatCannotBeReadKeepsEverything() {
        lib.add(1)
        lib.add(2)
        val vols = mapOf(1L to "external_primary", 2L to "external_primary")
        assertEquals(listOf(2L), offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, idData = setOf(1L), volumes = vols)).candidates.map { it.item.id })
        val unknown = offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, idDataUnknown = true, volumes = vols), options = FreeUpOptions(includeFavourites = true, includePrivate = true))
        assertTrue(unknown.candidates.isEmpty())
        assertEquals(2, unknown.kept[KeptReason.ID_DATA])
    }

    @Test
    fun inUseRecoveryCopiesAndTheVaultStay() {
        lib.add(1)
        lib.add(2, name = "IMG_2_original.jpg")
        lib.add(3, name = "IMG_3_unfinished (1).jpg")
        lib.add(4)
        lib.add(5)
        val vols = (1L..5L).associateWith { "external_primary" }
        val o = offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, inUse = setOf(1L), vaultOffered = setOf(4L), volumes = vols))
        assertEquals(listOf(5L), o.candidates.map { it.item.id })
        assertEquals(1, o.kept[KeptReason.IN_USE])
        assertEquals(2, o.kept[KeptReason.RECOVERY_COPY])
        assertEquals(1, o.kept[KeptReason.VAULT])
        assertTrue(offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, inUseUnknown = true, volumes = vols)).candidates.isEmpty())
    }

    @Test
    fun aPhotoOnTheDestinationsCardOrOfAnUnknownVolumeStays() {
        lib.add(1, volume = "1234-abcd")
        lib.add(2)
        lib.add(3)
        val o = offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, volumes = mapOf(1L to "1234-abcd", 2L to "external_primary")))
        assertEquals(listOf(2L), o.candidates.map { it.item.id })
        assertEquals(2, o.kept[KeptReason.SAME_VOLUME])
    }

    @Test
    fun sameVolumeMatchesMediaStoreNamesToTreeIds() {
        assertTrue(FreeUpRules.sameVolume("external_primary", "primary"))
        assertTrue(FreeUpRules.sameVolume("1234-abcd", "1234-ABCD"))
        assertFalse(FreeUpRules.sameVolume("external_primary", "1234-ABCD"))
        assertFalse(FreeUpRules.sameVolume("5678-ef01", "1234-ABCD"))
        assertTrue(FreeUpRules.sameVolume("", "1234-ABCD"))
        assertTrue(FreeUpRules.sameVolume(null, "1234-ABCD"))
    }

    @Test
    fun aPairIsAllOrNoneAndHalfEligibleKeepsBoth() {
        lib.add(1, name = "PXL_1.jpg")
        lib.add(2, name = "PXL_1.mp4", video = true, favorite = true) // the clip stays (a favourite): the still stays with it
        lib.add(3, name = "RAW_3.dng")
        lib.add(4, name = "RAW_3.jpg")
        val o = offer()
        assertEquals(listOf(3L, 4L), o.candidates.map { it.item.id }.sorted())
        assertEquals(1, o.kept[KeptReason.PARTNER_KEPT])
        assertEquals(1, o.kept[KeptReason.FAVOURITE])
        assertEquals(o.candidates.first { it.item.id == 3L }.group, o.candidates.first { it.item.id == 4L }.group)
        // Photos only: the clip is not chosen, so the still stays too.
        val photos = offer(options = FreeUpOptions(kinds = FreeUpKinds.PHOTOS, includeFavourites = true))
        assertFalse(photos.candidates.any { it.item.id == 1L || it.item.id == 2L })
    }

    @Test
    fun aBurstIsOneGroupAndAPartnerNotBackedUpKeepsIt() {
        val a = lib.add(1, name = "00000IMG_00000_BURST20201010123456789_COVER.jpg")
        lib.add(2, name = "00001IMG_00001_BURST20201010123456789.jpg")
        val o = offer(ledger = ledgerOf(a))
        assertTrue(o.candidates.isEmpty())
        assertEquals(1, o.kept[KeptReason.PARTNER_KEPT])
    }

    @Test
    fun foldersAndKindsNotChosenAreCountedApart() {
        lib.add(1, folder = "DCIM/Camera/")
        lib.add(2, folder = "DCIM/Camera/", video = true, name = "VID_2.mp4")
        val c = BackupConfig(treeUri = FakeCopies.TREE, albums = setOf("DCIM/Camera/", "Pictures/Trips/"))
        lib.add(3, folder = "Pictures/Trips/")
        val items = lib.items()
        val o = FreeUpRules.offer(items, c, dest, ledgerOf(*items.toTypedArray()), emptyMap(), FreeUpFacts(copiesSettledBeforeMs = settled, volumes = items.associate { it.id to "external_primary" }),
            FreeUpOptions(kinds = FreeUpKinds.PHOTOS, folders = setOf("dcim/camera")), clock.t)
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertEquals(2, o.kept[KeptReason.NOT_CHOSEN])
    }

    @Test
    fun anItemInAStepOfItsOwnIsNotOfferedAgain() {
        val a = lib.add(1)
        val moving = FreeUpRecord(dest.target, dest.stamp, 1, "k", a.name, a.relativePath, a.mime, false, false, a.sizeBytes, a.modifiedSec * 1000, 0, "x", "d", false, 0, "", FreeUpState.MOVING, readLevel = ReadLevel.WHOLE)
        assertEquals(1, offer(records = mapOf(1L to moving)).kept[KeptReason.IN_PROGRESS])
        assertEquals(1, offer(records = mapOf(1L to moving.copy(state = FreeUpState.NO_MATCH))).candidates.size)
    }

    @Test
    fun aStampTakenBackWhileItsRequestIsOutIsNotOfferedSoTheCountsAreWhatACheckReads() {
        val a = lib.add(1)
        lib.add(2)
        val quick = FreeUpRecord(
            dest.target, dest.stamp, 1, "k", a.name, a.relativePath, a.mime, false, false, a.sizeBytes, a.modifiedSec * 1000, 0, "x", "d", false, 0, "",
            FreeUpState.VERIFIED, verifiedAt = clock.t - 60_000, readLevel = ReadLevel.QUICK, copyTag = "t", revoked = true, sentAt = clock.t - 30_000,
        )
        // The check leaves it for recovery (FreeUpChecker, by the same rule): the offer does not count it as still to check.
        assertTrue(FreeUpRules.waitsForRecovery(quick))
        val o = offer(records = mapOf(1L to quick))
        assertEquals(listOf(2L), o.candidates.map { it.item.id })
        assertEquals(1, o.kept[KeptReason.IN_PROGRESS])
        // Taken back with no request out, it is checked again and so offered; one that is still a check is offered as checked.
        for (r in listOf(quick.copy(sentAt = 0), quick.copy(revoked = false), quick.copy(state = FreeUpState.NO_MATCH))) {
            assertFalse(FreeUpRules.waitsForRecovery(r))
            assertEquals(2, offer(records = mapOf(1L to r)).candidates.size)
        }
        assertFalse(FreeUpRules.waitsForRecovery(null))
    }

    @Test
    fun aBucketIsRefusedBeforeAnyLedgerRowIsReadSoARowHeldByAnotherFilesObjectNeverFreesAPhoto() {
        // A bucket's rows (an uploaded file's, or one recorded as held by another file's object, sealed-bucket/spec/DEDUP.md) are filed under its cloud id. Free up space
        // refuses a bucket before it has a destination, and every destination it can have reads a drive's rows.
        val bucket = BackupConfig().withCloud(BackupTargetIds.cloud("s3.example.com", "photos", ""), "photos on s3.example.com")
        val (d, why) = FreeUpRules.destinationOf(bucket)
        assertNull(d)
        assertEquals(FreeUpRefusal.CLOUD_DESTINATION, why)
        assertTrue(FreeUpRules.destinationOf(config).first!!.target.startsWith("saf:"))
    }

    @Test
    fun aDestinationOnThisPhoneOrOfAnotherProviderIsRefused() {
        assertEquals(FreeUpRefusal.NO_DESTINATION, FreeUpRules.destinationOf(BackupConfig()).second)
        // A destination without a tree is the cloud (after the cloud backup's merge): not "Back up first".
        assertTrue(FreeUpRules.isCloud(treeUri = null, hasDestination = true))
        assertFalse(FreeUpRules.isCloud(treeUri = null, hasDestination = false))
        assertFalse(FreeUpRules.isCloud(treeUri = FakeCopies.TREE, hasDestination = true))
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, FreeUpRules.destinationOf(BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups")).second)
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, FreeUpRules.destinationOf(BackupConfig(treeUri = "content://com.example.provider/tree/root")).second)
        val (d, why) = FreeUpRules.destinationOf(config)
        assertNull(why)
        assertEquals("saf:${FakeCopies.TREE}", d!!.target)
        assertEquals("vol:1234-abcd", d.stamp)
        assertEquals("1234-ABCD", d.volumeId)
    }

    /** Every tree shape the system picker gives (measured on the emulator, docs/FREE_UP_SPACE.md section 10), and some it may. */
    @Test
    fun everyTreeShapeIsToldApart() {
        fun why(tree: String) = FreeUpRules.destinationOf(BackupConfig(treeUri = tree)).second
        val storage = "content://com.android.externalstorage.documents/tree/"
        // The phone's own storage, at its top, nested, and through the provider's Documents root ("home").
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "primary%3ADocuments%2FPhotoBackup"))
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "home%3APhotoBackup"))
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "home%3A"))
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "HOME%3AA%2FB"))
        // Another provider: Downloads (its ids are "raw:" paths or "msf:" numbers), a cloud app, anything else.
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why("content://com.android.providers.downloads.documents/tree/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2FPhotoBackup"))
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why("content://com.android.providers.downloads.documents/tree/msf%3A1234"))
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why("content://com.example.cloud.documents/tree/root"))
        // Not a tree at all, or a tree with no root id.
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why(storage.removeSuffix("tree/") + "document/1234-ABCD%3AX"))
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why(storage + "%3AX"))
        // A card or a USB drive, at its top or nested: a destination, whose volume is asked about at run time.
        for (tree in listOf(storage + "37ED-1911%3AFreeUpProbe", storage + "37ED-1911%3AFreeUpProbe%2Finner")) {
            val (d, refusal) = FreeUpRules.destinationOf(BackupConfig(treeUri = tree))
            assertNull(refusal)
            assertEquals("37ED-1911", d!!.volumeId)
        }
    }

    @Test
    fun onlyAMountedVolumeThatIsNotThePhonesOwnLetsItGoOn() {
        val phone = StorageVolumeInfo(uuid = null, primary = true, mounted = true)
        val card = StorageVolumeInfo(uuid = "1234-abcd", primary = false, mounted = true)
        assertNull(FreeUpRules.volumeRefusal(dest, listOf(phone, card)))
        // Unplugged, listed but not mounted, or a volume of another id: not connected.
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, listOf(phone)))
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, listOf(phone, card.copy(mounted = false))))
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, listOf(phone, card.copy(uuid = "1234-ABCE"))))
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, emptyList()))
        // That id on the phone's own storage (adopted storage): on this phone.
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, FreeUpRules.volumeRefusal(dest, listOf(card.copy(primary = true))))
        // A destination whose root is the phone's own, however it got here.
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, FreeUpRules.volumeRefusal(dest.copy(volumeId = "home"), listOf(phone, card)))
    }

    @Test
    fun aCheckIsValidADayAtTheDestinationAndStampItWasMadeAt() {
        val r = FreeUpRecord(dest.target, dest.stamp, 1, "k", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "d", false, 0, "", FreeUpState.VERIFIED, verifiedAt = clock.t - 1000, readLevel = ReadLevel.WHOLE)
        assertTrue(FreeUpRules.isValid(r, dest, clock.t, inFull = false))
        assertFalse(FreeUpRules.isValid(r.copy(verifiedAt = clock.t - FreeUpLimits.VALID_MS), dest, clock.t, inFull = false))
        assertFalse(FreeUpRules.isValid(r.copy(verifiedAt = clock.t + 1000), dest, clock.t, inFull = false)) // a clock that went back
        assertFalse(FreeUpRules.isValid(r.copy(stamp = "vol:other"), dest, clock.t, inFull = false))
        assertFalse(FreeUpRules.isValid(r.copy(target = "saf:other"), dest, clock.t, inFull = false))
        assertFalse(FreeUpRules.isValid(r.copy(sha256 = ""), dest, clock.t, inFull = false))
        assertFalse(FreeUpRules.isValid(r.copy(state = FreeUpState.NO_MATCH), dest, clock.t, inFull = false))
    }

    @Test
    fun batchesAreNeverOverTwoHundredAndKeepGroupsWhole() {
        fun rec(id: Long, group: String = "", of: Int = 1) = FreeUpRecord(dest.target, dest.stamp, id, "k$id", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "d", false, id, group, FreeUpState.VERIFIED, verifiedAt = clock.t - 1, groupSize = of, readLevel = ReadLevel.WHOLE)
        val records = (1L..450L).map { if (it in 199L..202L) rec(it, "g", 4) else rec(it) }
        val batches = FreeUpRules.batches(records, dest, clock.t, inFull = false)
        assertTrue(batches.all { it.size <= 200 })
        assertEquals(200, FreeUpLimits.BATCH_SIZE)
        assertEquals(450, batches.sumOf { it.size })
        assertEquals(1, batches.count { b -> b.any { it.group == "g" } })
        // A group with one member that is not valid does not go at all; a group too big for one request neither.
        val broken = FreeUpRules.batches(listOf(rec(1, "p", 2), rec(2, "p", 2).copy(state = FreeUpState.NO_MATCH)), dest, clock.t, inFull = false)
        assertTrue(broken.isEmpty())
        val huge = FreeUpRules.batches((1L..201L).map { rec(it, "burst", 201) }, dest, clock.t, inFull = false)
        assertTrue(huge.isEmpty())
    }

    @Test
    fun privateFoldersThatCannotBeReadKeepEveryPhotoUnlessPrivateIsIncluded() {
        lib.add(1)
        val facts = FreeUpFacts(copiesSettledBeforeMs = settled, privateUnknown = true, volumes = mapOf(1L to "external_primary"))
        assertEquals(1, offer(facts = facts).kept[KeptReason.PRIVATE_FOLDER])
        assertEquals(listOf(1L), offer(facts = facts, options = FreeUpOptions(includePrivate = true)).candidates.map { it.item.id })
    }

    @Test
    fun aCopyWrittenInTheLastDayOrSinceThePhoneLastStartedStays() {
        val item = lib.add(1)
        val (key, row) = backedUp(item).second.let { it.key to it }
        fun keptWith(copyAtMs: Long, settledBefore: Long) =
            offer(ledger = mapOf(key to row.copy(atMs = copyAtMs)), facts = FreeUpFacts(copiesSettledBeforeMs = settledBefore, volumes = mapOf(1L to "external_primary")))
        val restarted = clock.t - day // the phone restarted a day ago, or the drive was last seen unplugged then
        assertEquals(1, keptWith(clock.t - 2 * 3_600_000, restarted).kept[KeptReason.COPY_JUST_WRITTEN]) // two hours old
        assertEquals(1, keptWith(clock.t - FreeUpLimits.COPY_SETTLE_MS + 1, clock.t).kept[KeptReason.COPY_JUST_WRITTEN])
        assertEquals(1, keptWith(clock.t - 3 * day, clock.t - 5 * day).kept[KeptReason.COPY_JUST_WRITTEN]) // written since the last start
        assertEquals(1, keptWith(0, restarted).kept[KeptReason.COPY_JUST_WRITTEN]) // no time: not known to be old
        assertEquals(1, keptWith(clock.t - 3 * day, 0).kept[KeptReason.COPY_JUST_WRITTEN]) // the last start not known
        assertEquals(listOf(1L), keptWith(clock.t - 3 * day, restarted).candidates.map { it.item.id })
        assertEquals(FreeUpLimits.COPY_SETTLE_MS, day)
    }

    @Test
    fun ofItemsThatShareOneCopyOnlyOneIsOfferedAndNoneOnceTheCopyFreedAnother() {
        val a = lib.add(1)
        val b = lib.add(2, name = "IMG_1 copy.jpg") // identical bytes: the backup found its copy already there and kept one
        val c = lib.add(3)
        val ledger = listOf(backedUp(a, "2025/11/IMG_1.jpg").second, backedUp(b, "2025/11/img_1.JPG").second, backedUp(c, "2025/11/IMG_3.jpg").second)
            .associateBy { it.key }
        val o = offer(ledger = ledger)
        assertEquals(listOf(1L, 3L), o.candidates.map { it.item.id }.sorted())
        assertEquals(1, o.kept[KeptReason.SHARES_A_COPY])
        // The copy already freed item 9 (moved or freed before): neither of the two that share it goes.
        val freed = FreeUpRecord(dest.target, dest.stamp, 9, "k9", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "2025/11/IMG_1.jpg", false, 0, "", FreeUpState.FREED, readLevel = ReadLevel.WHOLE)
        val after = offer(ledger = ledger, records = mapOf(9L to freed))
        assertEquals(listOf(3L), after.candidates.map { it.item.id })
        assertEquals(2, after.kept[KeptReason.SHARES_A_COPY])
    }

    @Test
    fun aCandidateKnowsItsGroupsSizeAndABatchNeedsTheWholeGroupCheckedAndOffered() {
        lib.add(3, name = "RAW_3.dng")
        lib.add(4, name = "RAW_3.jpg")
        lib.add(5)
        val o = offer()
        assertEquals(mapOf(3L to 2, 4L to 2, 5L to 1), o.candidates.associate { it.item.id to it.groupSize })
        fun rec(id: Long, group: String = "", of: Int = 1) = FreeUpRecord(dest.target, dest.stamp, id, "k$id", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "d$id", false, id, group, FreeUpState.VERIFIED, verifiedAt = clock.t - 1, groupSize = of, readLevel = ReadLevel.WHOLE)
        val pair = listOf(rec(3, "g", 2), rec(4, "g", 2))
        assertEquals(listOf(listOf(3L, 4L)), FreeUpRules.batches(pair, dest, clock.t, inFull = false).map { b -> b.map { it.mediaId } })
        // A check that stopped between the two: one record of a group of two never moves.
        assertTrue(FreeUpRules.batches(listOf(rec(3, "g", 2)), dest, clock.t, inFull = false).isEmpty())
        // A record from before the size was kept never moves as part of a group.
        assertTrue(FreeUpRules.batches(listOf(rec(3, "g", 0), rec(4, "g", 0)), dest, clock.t, inFull = false).isEmpty())
        // Offered now: only those, and a group only at the size it has now.
        val offered = mapOf(3L to 2, 4L to 2, 5L to 1)
        assertEquals(listOf(3L, 4L, 5L), FreeUpRules.batches(pair + rec(5), dest, clock.t, offered = offered, inFull = false).flatten().map { it.mediaId })
        assertEquals(listOf(3L, 4L), FreeUpRules.batches(pair + rec(5), dest, clock.t, offered = offered - 5L, inFull = false).flatten().map { it.mediaId })
        assertTrue(FreeUpRules.batches(pair, dest, clock.t, offered = mapOf(3L to 3, 4L to 3), inFull = false).isEmpty())
        assertTrue(FreeUpRules.batches(pair, dest, clock.t, offered = mapOf(3L to 2), inFull = false).isEmpty())
    }

    @Test
    fun aStoreIsReadWholeOnlyWhenItsLoaderSaysSoAndNoDamagedCopyIsNewerThanIt() {
        val dir = java.nio.file.Files.createTempDirectory("facts").toFile()
        try {
            val file = java.io.File(dir, "albums.json")
            val bak = java.io.File(dir, "albums.json.bak")
            assertTrue(FreeUpFactsReader.readWhole(true, file)) // never written: nothing to know
            assertFalse(FreeUpFactsReader.readWhole(false, file))
            bak.writeText("damaged")
            bak.setLastModified(2_000_000)
            assertFalse(FreeUpFactsReader.readWhole(true, file)) // put aside, nothing written since: what it held is not known
            file.writeText("{}")
            file.setLastModified(1_000_000)
            assertFalse(FreeUpFactsReader.readWhole(true, file))
            file.setLastModified(3_000_000)
            assertTrue(FreeUpFactsReader.readWhole(true, file)) // written again since: the user's own new state
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun row(trashedAtMs: Long?, size: Long = 10, modifiedSec: Long = 5) = LocalRow(
        1, size, modifiedSec, 3, trashed = trashedAtMs != null,
        expiresSec = trashedAtMs?.let { (it + FreeUpLimits.TRASH_KEEPS_MS) / 1000 } ?: 0, volume = "external_primary",
    )

    private fun asked(sentAt: Long, expiresSec: Long = 0) = FreeUpRecord(
        dest.target, dest.stamp, 1, "k", "n", "f", "image/jpeg", false, false, 10, 5_000, 3, "sha", "d", false, 0, "",
        FreeUpState.VERIFIED, verifiedAt = sentAt - 1, sentAt = sentAt, expiresSec = expiresSec,
        readLevel = ReadLevel.WHOLE,
    )

    @Test
    fun aTrashIsALateAllowOnlyWithinTenMinutesOfTheRequest() {
        val sent = clock.t
        assertEquals(sent, FreeUpRules.trashedAtMs(row(sent)))
        assertTrue(FreeUpRules.answers(asked(sent), row(sent + 1_000)))
        assertTrue(FreeUpRules.answers(asked(sent), row(sent + FreeUpLimits.LATE_ALLOW_MS)))
        assertTrue(FreeUpRules.answers(asked(sent), row(sent - 4_000))) // Android's whole seconds, a moment before the request returned
        assertFalse(FreeUpRules.answers(asked(sent), row(sent - 25_000))) // with no first stamp, long before the request: not its
        assertFalse(FreeUpRules.answers(asked(sent), row(sent + FreeUpLimits.LATE_ALLOW_MS + 1_000))) // the Vault, an hour later
        assertFalse(FreeUpRules.answers(asked(sent), row(sent - 60_000))) // trashed before the request
        assertFalse(FreeUpRules.answers(asked(0), row(sent))) // never asked
        assertFalse(FreeUpRules.answers(asked(sent), row(sent).copy(expiresSec = 0))) // no expiry date: not known
        assertFalse(FreeUpRules.answers(asked(sent), row(null)))
        assertEquals(10L * 60 * 1000, FreeUpLimits.LATE_ALLOW_MS)
        assertEquals(30L * 24 * 3600 * 1000, FreeUpLimits.TRASH_KEEPS_MS)
    }

    @Test
    fun aRequestStampedAgainAfterSlowWritesStillOwnsWhatItsFirstWritesTrashed() {
        // With media management 200 renames on a slow card can take more than 30 s: the request is stamped before them (firstSentAt)
        // and again once it returns (sentAt). The first stamp is the lower bound, the second the start of the late-Allow window.
        val first = clock.t
        val second = first + 45_000
        val r = asked(second).copy(firstSentAt = first)
        assertTrue(FreeUpRules.answers(r, row(second - 40_000))) // trashed by the first writes, 40 s before the second stamp
        assertTrue(FreeUpRules.answers(r, row(first - 4_000))) // the first stamp less Android's whole seconds
        assertFalse(FreeUpRules.answers(r, row(first - 60_000))) // before the request went out: something else's
        assertTrue(FreeUpRules.answers(r, row(second + FreeUpLimits.LATE_ALLOW_MS)))
        assertFalse(FreeUpRules.answers(r, row(second + FreeUpLimits.LATE_ALLOW_MS + 1_000)))
        assertFalse(FreeUpRules.answers(asked(second), row(second - 40_000))) // no first stamp: the second alone counts
        // A first stamp after the second is not believed (not written by this app): the second alone counts, either way.
        assertFalse(FreeUpRules.answers(asked(second).copy(firstSentAt = second + 1), row(second - 40_000)))
        assertTrue(FreeUpRules.answers(asked(second).copy(firstSentAt = second + 60_000), row(second + 1_000)))
    }

    @Test
    fun aRecordInTrashIsStillOursOnlyWhileItsRowIsTheOneItPutThere() {
        val moved = row(clock.t)
        val r = asked(clock.t).copy(state = FreeUpState.IN_TRASH, expiresSec = moved.expiresSec)
        assertTrue(FreeUpRules.stillAsMoved(r, moved))
        assertFalse(FreeUpRules.stillAsMoved(r, row(clock.t + 60_000))) // taken out and trashed again: a new expiry date
        assertFalse(FreeUpRules.stillAsMoved(r, moved.copy(sizeBytes = 11))) // edited
        assertFalse(FreeUpRules.stillAsMoved(r, moved.copy(modifiedSec = 6)))
        assertFalse(FreeUpRules.stillAsMoved(r, moved.copy(trashed = false)))
        assertTrue(FreeUpRules.stillAsMoved(r.copy(expiresSec = 0), row(clock.t + 60_000))) // no expiry kept: size and time decide
        val changed = r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.CHANGED_WHILE_MOVED, sizeBytes = 99)
        assertTrue(FreeUpRules.sameTrash(changed, moved))
        assertFalse(FreeUpRules.sameTrash(changed, row(clock.t + 60_000)))
        assertFalse(FreeUpRules.sameTrash(changed.copy(expiresSec = 0), moved))
        assertFalse(FreeUpRules.sameTrash(changed, moved.copy(trashed = false)))
    }

    @Test
    fun anUnplugIsNotedOnlyWhenAndroidAnsweredWithTheWholeList() {
        val phone = StorageVolumeInfo(null, primary = true, mounted = true)
        assertTrue(FreeUpRules.unplugSeen(listOf(phone), FreeUpRefusal.NOT_CONNECTED))
        assertFalse(FreeUpRules.unplugSeen(null, FreeUpRefusal.NOT_CONNECTED)) // no answer
        assertFalse(FreeUpRules.unplugSeen(emptyList(), FreeUpRefusal.NOT_CONNECTED)) // a list without the phone's own is not whole
        assertFalse(FreeUpRules.unplugSeen(listOf(phone), null))
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, null))
    }

    @Test
    fun copiesSettleAtTheStartOfThePhoneOrAnUnplugOfThisBoot() {
        val started = clock.t - 3_600_000
        fun settled(away: AwayNote?, boot: Int? = 5) = FreeUpRules.settledBefore(clock.t, 3_600_000, boot, away)
        assertEquals(started, settled(null))
        assertEquals(clock.t - 60_000, settled(AwayNote(clock.t - 60_000, 5)))
        assertEquals(started, settled(AwayNote(clock.t - 60_000, 4))) // another boot
        assertEquals(started, settled(AwayNote(clock.t + 3_600_000, 5))) // after now: the clock was set back since
        assertEquals(started, settled(AwayNote(clock.t - 60_000, -1), boot = null)) // the boot cannot be told
        assertEquals(started, settled(AwayNote(clock.t - 60_000, -1)))
        assertEquals(started, settled(AwayNote(clock.t - 7_200_000, 5))) // before the start: the start counts
    }

    @Test
    fun theRefusalsComeInTheirOrderAndEachIsAskedOnlyWhenTheOnesBeforePassed() {
        val asked = mutableListOf<String>()
        fun refusal(
            destination: Pair<FreeUpDestination?, FreeUpRefusal?> = dest to null,
            volume: FreeUpRefusal? = null,
            photos: Boolean = true,
            location: Boolean = true,
            grant: Boolean = true,
            vault: Boolean = false,
            backup: Boolean = false,
            reachable: Boolean? = true,
        ): FreeUpRefusal? {
            asked.clear()
            return FreeUpRules.refusalOf(
                destination,
                volume = { asked += "volume"; volume },
                photoAccess = { asked += "photos"; photos },
                locationAccess = { asked += "location"; location },
                grant = { asked += "grant"; grant },
                vaultOpen = { asked += "vault"; vault },
                backupRunning = { asked += "backup"; backup },
                reachable = reachable?.let { r -> { asked += "reachable"; r } },
            )
        }
        assertEquals(FreeUpRefusal.NO_DESTINATION, refusal(destination = null to null))
        assertEquals(FreeUpRefusal.IN_ANDROID_FOLDER, refusal(destination = null to FreeUpRefusal.IN_ANDROID_FOLDER))
        assertTrue(asked.isEmpty())
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, refusal(volume = FreeUpRefusal.ON_THIS_PHONE, photos = false))
        assertEquals(listOf("volume"), asked)
        assertEquals(FreeUpRefusal.NO_PHOTO_ACCESS, refusal(photos = false, location = false))
        assertEquals(FreeUpRefusal.LOCATION_ACCESS_OFF, refusal(location = false, grant = false))
        assertEquals(FreeUpRefusal.NO_GRANT, refusal(grant = false, vault = true))
        assertEquals(FreeUpRefusal.VAULT_IMPORT_OPEN, refusal(vault = true, backup = true))
        assertEquals(FreeUpRefusal.BACKUP_RUNNING, refusal(backup = true, volume = FreeUpRefusal.NOT_CONNECTED))
        // An unplugged drive comes after a backup that runs (the check waits for the backup, then finds the drive gone).
        assertEquals(FreeUpRefusal.NOT_CONNECTED, refusal(volume = FreeUpRefusal.NOT_CONNECTED, reachable = false))
        assertEquals(listOf("volume", "photos", "location", "grant", "vault", "backup"), asked)
        assertEquals(FreeUpRefusal.NOT_CONNECTED, refusal(reachable = false))
        assertEquals(null, refusal(reachable = null)) // the Choose numbers never wake the drive
        assertFalse("reachable" in asked)
        assertEquals(null, refusal())
        assertEquals(listOf("volume", "photos", "location", "grant", "vault", "backup", "reachable"), asked)
    }

    @Test
    fun aFolderInsideAndroidIsRefusedWhereverItIs() {
        fun of(path: String) = FreeUpRules.destinationOf(BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/1234-ABCD%3A$path", destName = "Stick")).second
        assertEquals(FreeUpRefusal.IN_ANDROID_FOLDER, of("Android%2Fmedia%2Fcom.example"))
        assertEquals(FreeUpRefusal.IN_ANDROID_FOLDER, of("android%2Fdata"))
        assertEquals(FreeUpRefusal.IN_ANDROID_FOLDER, of("Android"))
        assertEquals(null, of("AndroidBackups"))
        assertEquals(null, of("Pictures%2FAndroid"))
        assertEquals(null, of("Backup"))
        assertEquals(null, of(""))
    }

    @Test
    fun aMissingRowIsGoneOnlyWithFullAccessAndItsVolumeMounted() {
        assertTrue(Absence.isGone("external_primary", fullAccess = true, mounted = listOf("external_primary")))
        assertTrue(Absence.isGone("1234-abcd", fullAccess = true, mounted = listOf("external_primary", "1234-ABCD")))
        assertFalse(Absence.isGone("1234-abcd", fullAccess = true, mounted = listOf("external_primary"))) // the card is out
        assertFalse(Absence.isGone("external_primary", fullAccess = false, mounted = listOf("external_primary"))) // partial access
        assertFalse(Absence.isGone("external_primary", fullAccess = true, mounted = null)) // MediaStore did not answer
        assertFalse(Absence.isGone("", fullAccess = true, mounted = listOf(""))) // a record from before the volume was kept
    }

    @Test
    fun aCheckStartsOnlyUnderTheChoicesTheMoveWillUse() {
        val asked = FreeUpOptions(ageDays = 90, folders = setOf("DCIM/Camera/"), includeFavourites = true)
        assertNull(FreeUpRules.choicesEnd(asked.copy(), asked))
        assertEquals(CheckEnd.NO_ROOM, FreeUpRules.choicesEnd(null, asked)) // the save did not finish: none are kept
        assertEquals(CheckEnd.STOPPED, FreeUpRules.choicesEnd(FreeUpOptions(), asked)) // an earlier check's are kept
        // A start under other choices (or none kept) replaces a check that waits under the old ones; the same again leaves it alone.
        assertTrue(FreeUpRules.replacesCheck(null, asked))
        assertTrue(FreeUpRules.replacesCheck(FreeUpOptions(), asked))
        assertFalse(FreeUpRules.replacesCheck(asked.copy(), asked))
    }

    @Test
    fun aPhotoWhoseCopyIsBeingDeletedFromTheCloudIsOfferedAsLittleAsOneNeverBackedUp() {
        val a = lib.add(1)
        val b = lib.add(2)
        val whole = listOf(a, b).associate { item -> backedUp(item).second.let { r -> r.key to r.copy(destPath = FakeBucketSession.pathOf(item.id)) } }
        assertEquals(listOf(1L, 2L), offer(ledger = FreeUpRules.stillBackedUp(whole, emptySet())).candidates.map { it.item.id })
        val o = offer(ledger = FreeUpRules.stillBackedUp(whole, setOf(FakeBucketSession.pathOf(2).substringAfterLast('/'))))
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertEquals("not counted as backed up", 1, o.backedUp)
        // The saved requests cannot be read: nothing is offered.
        val none = offer(ledger = FreeUpRules.stillBackedUp(whole, null))
        assertTrue(none.candidates.isEmpty())
        assertEquals(0, none.backedUp)
        // A drive's copy is a path, never an id: none of it is leaving.
        assertFalse(FreeUpRules.isLeaving("2026/12/IMG_1.jpg", setOf(FakeBucketSession.pathOf(1).substringAfterLast('/'))))
    }
}

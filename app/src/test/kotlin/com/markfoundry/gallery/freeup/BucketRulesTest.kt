package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.domain.BackupRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of Free up space for a bucket (sealed-bucket/spec/CLOUD_DELETE.md 11, 12.1 guard 1, 13.2): its destination, its refusals, what it offers. */
class BucketRulesTest {
    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val target = BackupTargetIds.cloud("s3.example.com", "photos", "")
    private val config = BackupConfig().withCloud(target, "photos on s3.example.com")
    private val stamp = "ab".repeat(32)
    private val dest = FreeUpRules.destinationOf(config, bucket = BucketPlace(stamp, null)).first!!

    private fun ledgerOf(vararg items: MediaItem): Map<String, BackupRecord> =
        items.associate { backedUp(it, destPath = FakeBucketSession.pathOf(it.id)).second.let { r -> r.key to r } }

    private fun offer(
        destination: FreeUpDestination = dest,
        items: List<MediaItem> = lib.items(),
        ledger: Map<String, BackupRecord> = ledgerOf(*items.toTypedArray()),
        facts: FreeUpFacts = FreeUpFacts(copiesSettledBeforeMs = FakeClock.NOW - FakeClock.DAY),
    ) = FreeUpRules.offer(items, config, destination, ledger, emptyMap(), facts, FreeUpOptions(), clock.t)

    @Test
    fun guard1_aBucketIsTheDestinationOnlyWithItsRepositorysStamp() {
        assertEquals(target, dest.target)
        assertEquals("repo:$stamp", dest.stamp)
        assertTrue(dest.isBucket)
        assertEquals("", dest.treeUri)
        assertEquals("", dest.volumeId)
        // What the phone could not read of it is a refusal, never a destination made up without a stamp.
        for (place in listOf(null, BucketPlace(null, null), BucketPlace("", null))) {
            val (d, why) = FreeUpRules.destinationOf(config, bucket = place)
            assertNull(d)
            assertEquals(FreeUpRefusal.CLOUD_DESTINATION, why)
        }
        assertEquals(FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRules.destinationOf(config, bucket = BucketPlace(stamp, FreeUpRefusal.BUCKET_NO_CONSENT)).second)
        // Another repository in the same place (the bucket emptied and backed up again, another key) is another destination.
        assertTrue(FreeUpRules.destinationOf(config, bucket = BucketPlace("cd".repeat(32), null)).first!!.stamp != dest.stamp)
        // A drive's place is never read for a bucket, and a bucket's never for a drive.
        assertTrue(!FreeUpRules.destinationOf(BackupConfig(treeUri = FakeCopies.TREE), bucket = BucketPlace(stamp, null)).first!!.isBucket)
    }

    @Test
    fun theBackupsOwnBucketThatCannotBeUsedNowIsNamedWithWhyAndNoBackupOrADriveNeverIs() {
        // Consent off, the saved key, the format, the place: still the backup's bucket, with the reason the phone gave.
        for (why in listOf(FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_NEWER_FORMAT, FreeUpRefusal.CLOUD_DESTINATION)) {
            val place = FreeUpRules.destinationOf(config, bucket = BucketPlace(null, why))
            assertEquals("$why", RefusedBucket(target, why), FreeUpRules.refusedOf(config, place))
        }
        // Nothing read of it, or no stamp: the place's own refusal.
        for (place in listOf(null, BucketPlace("", null))) {
            assertEquals("$place", RefusedBucket(target, FreeUpRefusal.CLOUD_DESTINATION), FreeUpRules.refusedOf(config, FreeUpRules.destinationOf(config, bucket = place)))
        }
        // A bucket it can use, a drive (whatever its refusal), or no backup: none.
        assertNull(FreeUpRules.refusedOf(config, dest to null))
        val drive = BackupConfig(treeUri = FakeCopies.TREE)
        assertNull(FreeUpRules.refusedOf(drive, FreeUpRules.destinationOf(drive)))
        assertNull(FreeUpRules.refusedOf(drive, null to FreeUpRefusal.NOT_CONNECTED))
        val none = BackupConfig()
        assertEquals(FreeUpRefusal.NO_DESTINATION, FreeUpRules.destinationOf(none).second)
        assertNull(FreeUpRules.refusedOf(none, FreeUpRules.destinationOf(none)))
    }

    @Test
    fun theRefusalsComeInTheOrderOfTheWordsAndTheBucketIsAskedLast() {
        val facts = linkedMapOf("photos" to true, "location" to true, "vault" to false, "busy" to false, "unmetered" to true)
        var probed = 0
        fun refusal(probe: FreeUpRefusal? = null, ask: Boolean = true, destination: Pair<FreeUpDestination?, FreeUpRefusal?> = dest to null) = FreeUpRules.bucketRefusalOf(
            destination,
            photoAccess = { facts.getValue("photos") },
            locationAccess = { facts.getValue("location") },
            vaultOpen = { facts.getValue("vault") },
            busy = { facts.getValue("busy") },
            unmetered = { facts.getValue("unmetered") },
            probe = if (ask) ({ probed++; probe }) else null,
        )
        assertNull(refusal())
        assertEquals(FreeUpRefusal.BUCKET_WRONG_KEY, refusal(FreeUpRefusal.BUCKET_WRONG_KEY))
        assertNull(refusal(FreeUpRefusal.BUCKET_WRONG_KEY, ask = false))
        assertEquals(FreeUpRefusal.BUCKET_NO_CONSENT, refusal(destination = null to FreeUpRefusal.BUCKET_NO_CONSENT))
        // Each fact failing makes its own refusal, and the first failing one wins.
        val all = FreeUpRefusal.BUCKET_LIST_DAMAGED
        facts["unmetered"] = false
        assertEquals(FreeUpRefusal.BUCKET_OFFLINE, refusal(all))
        facts["busy"] = true
        assertEquals(FreeUpRefusal.BACKUP_RUNNING, refusal(all))
        facts["vault"] = true
        assertEquals(FreeUpRefusal.VAULT_IMPORT_OPEN, refusal(all))
        facts["location"] = false
        assertEquals(FreeUpRefusal.LOCATION_ACCESS_OFF, refusal(all))
        facts["photos"] = false
        assertEquals(FreeUpRefusal.NO_PHOTO_ACCESS, refusal(all))
        assertEquals(FreeUpRefusal.BUCKET_NO_CONSENT, refusal(all, destination = null to FreeUpRefusal.BUCKET_NO_CONSENT))
        // The bucket is asked only when everything before it passed.
        val before = probed
        refusal(all)
        assertEquals(before, probed)
        assertTrue(FreeUpRefusal.BUCKET_OFFLINE.offline && FreeUpRefusal.NOT_CONNECTED.offline && !FreeUpRefusal.BUCKET_LIST_DAMAGED.offline)
    }

    @Test
    fun aBucketSkipsTheVolumeRulesAndTheReadBackRuleOfADrive() {
        lib.add(1)
        lib.add(2)
        val ledger = ledgerOf(*lib.items().toTypedArray()).mapValues { (_, r) -> r.copy(atMs = clock.t - 60_000) } // uploaded a minute ago
        // The phone restarted before the copies were written and no volume of the photos is known: a drive would keep both.
        val facts = FreeUpFacts(copiesSettledBeforeMs = 0)
        val o = offer(ledger = ledger, facts = facts)
        assertEquals(listOf(1L, 2L), o.candidates.map { it.item.id })
        assertTrue(o.kept.isEmpty())
        val drive = FreeUpRules.offer(lib.items(), BackupConfig(treeUri = FakeCopies.TREE), FakeCopies.DEST, ledger, emptyMap(), facts, FreeUpOptions(), clock.t)
        assertTrue(drive.candidates.isEmpty())
    }

    @Test
    fun aFileChangedSinceItsBackupSaysSoAndOneNeverBackedUpSaysNotYet() {
        val a = lib.add(1)
        lib.add(2)
        val changed = backedUp(a, destPath = FakeBucketSession.pathOf(1)).second.copy(sizeBytes = a.sizeBytes + 1)
        val o = offer(ledger = mapOf(changed.key to changed))
        assertTrue(o.candidates.isEmpty())
        assertEquals(1, o.kept[KeptReason.CHANGED_SINCE_BACKUP])
        assertEquals(1, o.kept[KeptReason.NOT_BACKED_UP_AS_NOW])
        // A drive says both the same way.
        val drive = FreeUpRules.offer(lib.items(), BackupConfig(treeUri = FakeCopies.TREE), FakeCopies.DEST, mapOf(changed.key to changed), emptyMap(), FreeUpFacts(), FreeUpOptions(), clock.t)
        assertEquals(2, drive.kept[KeptReason.NOT_BACKED_UP_AS_NOW])
        assertNull(drive.kept[KeptReason.CHANGED_SINCE_BACKUP])
    }

    @Test
    fun identicalFilesThatShareOneObjectOfferOneOfThem() {
        lib.add(1)
        lib.add(2)
        val shared = FakeBucketSession.pathOf(7)
        val ledger = lib.items().associate { backedUp(it, destPath = shared).second.let { r -> r.key to r } }
        val o = offer(ledger = ledger)
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertEquals(1, o.kept[KeptReason.SHARES_A_COPY])
    }
}

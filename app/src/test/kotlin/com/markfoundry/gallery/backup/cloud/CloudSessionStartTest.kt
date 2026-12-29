package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.vault.FakeDeviceKey
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a run is told when it cannot start from what is saved: each cause has its own words, and "the key was refused" is only said after a bucket refused it. */
class CloudSessionStartTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ready = CloudConfig(provider = CloudProvider.B2, host = "s3.example.com", region = "us-west-004", bucket = "b", consentHost = "s3.example.com", consentBucket = "b")
    private val file by lazy { File(tmp.newFolder(), "s.bin") }
    private val phoneKey = FakeDeviceKey()

    private val readyTarget = com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.example.com", "b", "")

    private fun save(target: String = readyTarget) = CloudSecrets(file, phoneKey).save("id", "secret", CloudCode.generate(), ByteArray(32) { 1 }, target)

    @Test
    fun secretsThatCannotBeOpenedAreTheirOwnReasonAndNotARefusedKey() {
        save()
        // The phone's key is another one now (a reset or restored phone): the file is there and does not open.
        val loaded = CloudSecrets(file, FakeDeviceKey()).load()
        assertNull(loaded)
        assertEquals(CloudWhy.NO_SECRETS, CloudSession.cannotStart(ready, loaded))
        assertEquals(CloudWhy.NO_SECRETS, CloudSession.cannotStart(ready, CloudSecrets(File(tmp.newFolder(), "none.bin"), phoneKey).load()))
    }

    @Test
    fun aSavedMasterKeyOfZerosIsAsGoodAsNoKeyAndTheRunDoesNotStart() {
        // What a phone that ran the first build holds when Back was pressed during Create: a master of 32 zero bytes, sealed like any other.
        CloudSecrets(file, phoneKey).save("id", "secret", CloudCode.generate(), ByteArray(32), readyTarget)
        val loaded = CloudSecrets(file, phoneKey).load()
        assertNotNull(loaded)
        assertEquals(CloudWhy.NO_SECRETS, CloudSession.cannotStart(ready, loaded))
        assertEquals("a short one is no key either", CloudWhy.NO_SECRETS, CloudSession.cannotStart(ready, CloudSecrets.Saved("id", "secret", loaded!!.code, ByteArray(16) { 1 }, readyTarget)))
    }

    @Test
    fun secretsKeptForAnotherDestinationAreNeverUsedForThisOne() {
        // A process death between keeping the new key and writing the new choices pairs the old destination with the new key: the run is refused, not started.
        for (other in listOf(
            com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.example.com", "other-bucket", ""),
            com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.example.com", "b", "phone/"),
            com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.other.example.com", "b", ""),
            "",
        )) {
            save(other)
            assertEquals("for [$other]", CloudWhy.NO_SECRETS, CloudSession.cannotStart(ready, CloudSecrets(file, phoneKey).load()))
        }
        save()
        assertNull(CloudSession.cannotStart(ready, CloudSecrets(file, phoneKey).load()))
    }

    @Test
    fun aSavedFolderNameWithTheBackupsOwnNameAsAPartIsRefusedWhenItIsLoaded() {
        for (prefix in listOf("o/", "phone/o/", "a/repo.json/", "k/x/", "s/", "phone/s/")) {
            val config = ready.copy(prefix = prefix)
            CloudSecrets(file, phoneKey).save("id", "secret", CloudCode.generate(), ByteArray(32) { 1 }, com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.example.com", "b", prefix))
            assertEquals(prefix, CloudWhy.BAD_FOLDER, CloudSession.cannotStart(config, CloudSecrets(file, phoneKey).load()))
        }
        save()
        assertNull(CloudSession.cannotStart(ready.copy(prefix = "phone/photos/").also { CloudSecrets(file, phoneKey).save("id", "secret", CloudCode.generate(), ByteArray(32) { 1 }, com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.example.com", "b", "phone/photos/")) }, CloudSecrets(file, phoneKey).load()))
    }

    @Test
    fun secretsThatOpenLetTheRunStart() {
        save()
        val loaded = CloudSecrets(file, phoneKey).load()
        assertNotNull(loaded)
        assertNull(CloudSession.cannotStart(ready, loaded))
    }

    @Test
    fun anUnsetOrUnallowedDestinationIsNamedBeforeTheSecretsAreLookedAt() {
        save()
        val loaded = CloudSecrets(file, phoneKey).load()
        assertEquals(CloudWhy.WRONG_ENDPOINT, CloudSession.cannotStart(CloudConfig(), loaded))
        assertEquals(CloudWhy.NOT_ALLOWED, CloudSession.cannotStart(ready.copy(consentHost = "", consentBucket = ""), loaded))
    }

    @Test
    fun aRunsRepositorySaysWhatTheSessionsCheckSaysForEverySavedState() {
        // A run asks the package's Repository over the app's folders and choices; a screen's session still checks what it loaded itself.
        val keep = tmp.newFolder()
        val cache = tmp.newFolder()
        val saved = File(keep, CloudStores.SECRETS_FILE)
        val configs = listOf(CloudConfig(), ready, ready.copy(consentHost = "", consentBucket = ""), ready.copy(prefix = "o/"), ready.copy(prefix = "phone/photos/"))
        val places = listOf(readyTarget, com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.example.com", "b", "phone/photos/"), com.markfoundry.gallery.backup.BackupTargetIds.cloud("s3.example.com", "other-bucket", ""), "", null)
        val said = HashSet<CloudWhy?>()
        for (config in configs) for (place in places) for (master in listOf(ByteArray(32) { 1 }, ByteArray(32))) {
            saved.delete()
            if (place != null) CloudSecrets(saved, phoneKey).save("id", "k", CloudCode.generate(), master, place)
            val expected = CloudSession.cannotStart(config, CloudSecrets(saved, phoneKey).load())
            assertEquals("$config, [$place]", expected, CloudSession.repository({ config }, keep, cache, phoneKey).cannotStart())
            said += expected
        }
        assertEquals("every answer is met", setOf(null, CloudWhy.WRONG_ENDPOINT, CloudWhy.NOT_ALLOWED, CloudWhy.BAD_FOLDER, CloudWhy.NO_SECRETS), said)
    }
}

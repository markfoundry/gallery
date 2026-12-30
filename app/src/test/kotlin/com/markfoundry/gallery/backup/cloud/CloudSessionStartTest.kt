package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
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
    private val keep by lazy { tmp.newFolder() }
    private val file by lazy { File(keep, CloudStores.SECRETS_FILE) }
    private val phoneKey = FakeDeviceKey()

    /** What a run, a screen's session and the caches are told: the app's repository over [config] and the secrets in [at], sealed by [key]. */
    private fun cannotStart(config: CloudConfig, key: SecretWrap = phoneKey, at: File = keep) = CloudSession.repository({ config }, at, tmp.newFolder(), key).cannotStart()

    private val readyTarget = com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.example.com", "b", "")

    private fun save(target: String = readyTarget) = CloudSecrets(file, phoneKey).save("id", "secret", CoreKit.newCode(), ByteArray(32) { 1 }, target)

    @Test
    fun secretsThatCannotBeOpenedAreTheirOwnReasonAndNotARefusedKey() {
        save()
        // The phone's key is another one now (a reset or restored phone): the file is there and does not open.
        val loaded = CloudSecrets(file, FakeDeviceKey()).load()
        assertNull(loaded)
        assertEquals(CloudWhy.NO_SECRETS, cannotStart(ready, key = FakeDeviceKey()))
        assertEquals(CloudWhy.NO_SECRETS, cannotStart(ready, at = tmp.newFolder()))
    }

    @Test
    fun aSavedMasterKeyOfZerosIsAsGoodAsNoKeyAndTheRunDoesNotStart() {
        // What a phone that ran the first build holds when Back was pressed during Create: a master of 32 zero bytes, sealed like any other.
        CloudSecrets(file, phoneKey).save("id", "secret", CoreKit.newCode(), ByteArray(32), readyTarget)
        val loaded = CloudSecrets(file, phoneKey).load()
        assertNotNull(loaded)
        assertEquals(CloudWhy.NO_SECRETS, cannotStart(ready))
        CloudSecrets(file, phoneKey).save("id", "secret", loaded!!.code, ByteArray(16) { 1 }, readyTarget)
        assertEquals("a short one is no key either", CloudWhy.NO_SECRETS, cannotStart(ready))
    }

    @Test
    fun secretsKeptForAnotherDestinationAreNeverUsedForThisOne() {
        // A process death between keeping the new key and writing the new choices pairs the old destination with the new key: the run is refused, not started.
        for (other in listOf(
            com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.example.com", "other-bucket", ""),
            com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.example.com", "b", "phone/"),
            com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.other.example.com", "b", ""),
            "",
        )) {
            save(other)
            assertEquals("for [$other]", CloudWhy.NO_SECRETS, cannotStart(ready))
        }
        save()
        assertNull(cannotStart(ready))
    }

    @Test
    fun aSavedFolderNameWithTheBackupsOwnNameAsAPartIsRefusedWhenItIsLoaded() {
        for (prefix in listOf("o/", "phone/o/", "a/repo.json/", "k/x/", "s/", "phone/s/")) {
            val config = ready.copy(prefix = prefix)
            CloudSecrets(file, phoneKey).save("id", "secret", CoreKit.newCode(), ByteArray(32) { 1 }, com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.example.com", "b", prefix))
            assertEquals(prefix, CloudWhy.BAD_FOLDER, cannotStart(config))
        }
        save()
        assertNull(cannotStart(ready.copy(prefix = "phone/photos/").also { CloudSecrets(file, phoneKey).save("id", "secret", CoreKit.newCode(), ByteArray(32) { 1 }, com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.example.com", "b", "phone/photos/")) }))
    }

    @Test
    fun secretsThatOpenLetTheRunStart() {
        save()
        val loaded = CloudSecrets(file, phoneKey).load()
        assertNotNull(loaded)
        assertNull(cannotStart(ready))
    }

    @Test
    fun anUnsetOrUnallowedDestinationIsNamedBeforeTheSecretsAreLookedAt() {
        save()
        assertEquals(CloudWhy.WRONG_ENDPOINT, cannotStart(CloudConfig()))
        assertEquals(CloudWhy.NOT_ALLOWED, cannotStart(ready.copy(consentHost = "", consentBucket = "")))
    }

    @Test
    fun theRepositorysAnswerForEverySavedStateIsTheFirstReasonInItsOrder() {
        // A run, a screen's session and the caches all ask the package's Repository over the app's folders and choices: one answer, in this order.
        val keep = tmp.newFolder()
        val cache = tmp.newFolder()
        val saved = File(keep, CloudStores.SECRETS_FILE)
        val configs = listOf(CloudConfig(), ready, ready.copy(consentHost = "", consentBucket = ""), ready.copy(prefix = "o/"), ready.copy(prefix = "phone/photos/"))
        val places = listOf(readyTarget, com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.example.com", "b", "phone/photos/"), com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("s3.example.com", "other-bucket", ""), "", null)
        val said = HashSet<CloudWhy?>()
        for (config in configs) for (place in places) for (master in listOf(ByteArray(32) { 1 }, ByteArray(32))) {
            saved.delete()
            if (place != null) CloudSecrets(saved, phoneKey).save("id", "k", CoreKit.newCode(), master, place)
            val expected = when {
                !config.configured -> CloudWhy.WRONG_ENDPOINT
                !config.consents(config.host, config.bucket) -> CloudWhy.NOT_ALLOWED
                config.prefix == "o/" -> CloudWhy.BAD_FOLDER
                place != com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud(config.host, config.bucket, config.prefix) || master.all { it == 0.toByte() } -> CloudWhy.NO_SECRETS
                else -> null
            }
            assertEquals("$config, [$place]", expected, CloudSession.repository({ config }, keep, cache, phoneKey).cannotStart())
            said += expected
        }
        assertEquals("every answer is met", setOf(null, CloudWhy.WRONG_ENDPOINT, CloudWhy.NOT_ALLOWED, CloudWhy.BAD_FOLDER, CloudWhy.NO_SECRETS), said)
    }
}

package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.BucketCall
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketDoor
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import java.io.IOException
import java.security.ProviderException
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A setup for a host, against a bucket that checks every signature: the attempt's client and consent, the steps, what the device holds, the keys. */
class BucketSetupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()) }
    private val keep by lazy { tmp.newFolder() }
    private val wrap = FakeDeviceWrap()
    private val made = ArrayList<SetupKeys>()
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()
    @Volatile private var allowed = true
    private val asked = CopyOnWriteArrayList<Pair<String, String>>()
    private val consent = BucketConsent { host, bucket -> asked += host to bucket; allowed }
    private val place by lazy { Destination("127.0.0.1", rig.server.bucket, rig.prefix, rig.server.region) }
    private val log = RecordingLog()

    /** Every door the host gave, in order. */
    private val opened = CopyOnWriteArrayList<BucketDoor?>()

    @After
    fun stop() = rig.close()

    /** As the app's: a new gateway with a transport of its own for each attempt. [asks] false: a door that never asks the consent itself. */
    private fun doors(asks: Boolean = true, host: (Destination) -> String = { it.host }, bucket: (Destination) -> String = { it.bucket }) = BucketDoors { to, access ->
        BucketGateway(LoopbackNet.bucketPolicy(host(to), bucket(to), rig.server.port), LoopbackNet.transport(), if (asks) consent else BucketConsent { _, _ -> true }, access, to.region)
            .also { opened += it }
    }

    private fun setup(doors: BucketDoors = doors(), wrap: SecretWrap = this.wrap) = CoreKit.watchedSetup(Host(keep, tmp.newFolder(), wrap, doors, consent, log), made, loads)

    private fun attempt(setup: BucketSetup = setup()) = checkNotNull(setup.attempt(place, rig.server.credentials) { false })

    private fun save(targetId: String, master: ByteArray) {
        val access = rig.server.credentials
        CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).save(access.keyId, access.secret, rig.code, master, targetId)
    }

    private fun zero(bytes: ByteArray) = bytes.all { it == 0.toByte() }

    private fun assertDiscarded(what: String, keys: SetupKeys) {
        assertTrue("$what: the master key", zero(CoreKit.masterOf(keys)))
        assertTrue("$what: the code", zero(CoreKit.codeBytes(keys.code)))
    }

    private fun writes() = rig.server.requests.filter { it.method != "GET" && it.method != "HEAD" }

    // ------------------------------------------------------------------------------------------------- what the device holds

    @Test
    fun whatTheDeviceHoldsIsSaidForEachCaseAndWhatWasLoadedIsWiped() {
        rig.writeRepo()
        val a = attempt()
        val keys = (a.open(rig.code) as SetupAttempt.Opened.Ok).keys
        val requests = rig.server.requests.size
        val rows = listOf(
            Triple("nothing saved", null, SetupAttempt.Held.NONE),
            Triple("another key at this place", place.targetId to CloudRepo.newMaster(), SetupAttempt.Held.OTHER_KEY),
            Triple("another key in a file that names no place", "" to CloudRepo.newMaster(), SetupAttempt.Held.OTHER_KEY),
            Triple("this key at another place", "cloud:s3.example.com/b/" to rig.master, SetupAttempt.Held.SAME_KEY_OTHER_PLACE),
            Triple("this key at this place", place.targetId to rig.master, SetupAttempt.Held.SAME_KEY_SAME_PLACE),
            Triple("this key in a file that names no place (an earlier build)", "" to rig.master, SetupAttempt.Held.SAME_KEY_SAME_PLACE),
        )
        for ((what, saved, held) in rows) {
            File(keep, "cloud-secrets.bin").delete()
            saved?.let { (targetId, master) -> save(targetId, master) }
            loads.clear()
            assertEquals(what, held, a.heldBefore(keys))
            assertEquals("$what: loaded once, or not at all", if (saved == null) 0 else 1, loads.size)
            for ((master, code) in loads) assertTrue("$what: wiped", zero(master) && zero(CoreKit.codeBytes(code)))
            assertArrayEquals("$what: the keys asked about are the caller's and stay", rig.master, CoreKit.masterOf(keys))
        }
        assertEquals("no request to look at the device", requests, rig.server.requests.size)
    }

    // ------------------------------------------------------------------------------------------------------------- the keys

    @Test
    fun aCopyIsKeysOfItsOwnADiscardZeroesBothAndThenGivesNoCopy() {
        val keys = attempt().newKeys()
        assertTrue(keys.usable)
        assertEquals(CloudCode.SECRET_BYTES, CoreKit.codeBytes(keys.code).size)
        assertEquals(32, CoreKit.masterOf(keys).size)
        assertEquals("never printed", "SetupKeys(hidden)", keys.toString())
        val copy = checkNotNull(keys.copy())
        assertNotSame(CoreKit.masterOf(keys), CoreKit.masterOf(copy))
        assertNotSame(CoreKit.codeBytes(keys.code), CoreKit.codeBytes(copy.code))
        assertArrayEquals(CoreKit.masterOf(keys), CoreKit.masterOf(copy))
        assertEquals(keys.code.text, copy.code.text)
        keys.discard()
        assertDiscarded("the discarded keys", keys)
        assertFalse(keys.usable)
        assertNull("no copy of keys that were discarded", keys.copy())
        assertTrue("the copy taken before is its own", copy.usable && !zero(CoreKit.codeBytes(copy.code)))
        val second = checkNotNull(copy.copy())
        copy.discard()
        copy.discard()
        assertDiscarded("a copy discarded twice", copy)
        assertTrue("and a copy of a copy is its own too", second.usable)
        assertEquals("every one is in what the setup handed out", listOf(keys, copy, second), made)
        assertFalse("two new keys are not the same", attempt().newKeys().code.text == second.code.text)
    }

    @Test
    fun aKeyOfZerosOrAShortOneIsNotUsableAndNothingIsWrittenWithIt() {
        val a = attempt()
        for (master in listOf(ByteArray(32), ByteArray(31) { 1 })) {
            val keys = CoreKit.setupKeys(CoreKit.newCode(), master)
            assertFalse(keys.usable)
            assertEquals(CloudSetup.Created.EmptyKey, a.create(keys))
            assertEquals(CloudSetup.Created.EmptyKey, a.writeMarker(keys))
        }
        assertTrue(writes().isEmpty())
    }

    // ------------------------------------------------------------------------------------------------------------ the steps

    @Test
    fun eachStepGivesWhatCloudSetupGivesOverTheSameBucket() {
        val a = attempt()
        // Empty: new, and a repository is made.
        assertEquals(CloudSetup.probe(rig.s3()), a.probe())
        assertEquals(CloudSetup.Probe.New, a.probe())
        val keys = a.newKeys()
        assertEquals(CloudSetup.Created.Done, a.create(keys) { true })
        assertEquals(listOf("k", "repo.json"), writes().map { it.key })
        assertArrayEquals("the key object wraps the keys' master", CoreKit.masterOf(keys), CloudRepo.unwrapMaster(keys.code, rig.objectBytes("k")))
        // Made: the same repository is confirmed again, another code is refused, and the probe says it is there.
        assertEquals(CloudSetup.create(rig.s3(), keys.code, CoreKit.masterOf(keys)), a.create(keys))
        assertEquals(CloudSetup.Created.Occupied, a.create(CoreKit.setupKeys(CoreKit.newCode(), CloudRepo.newMaster())))
        assertEquals(CloudSetup.probe(rig.s3()), a.probe())
        assertEquals(CloudSetup.Probe.Existing(CloudRepo.check(keys.code)), a.probe())
        // Opened with its code: keys of its own, on a copy of the code typed.
        val typed = (CloudCode.parse(keys.code.text) as CloudCode.Parsed.Ok).code
        val ok = a.open(typed) as SetupAttempt.Opened.Ok
        assertArrayEquals(CoreKit.masterOf(keys), CoreKit.masterOf(ok.keys))
        assertNotSame(CoreKit.codeBytes(typed), CoreKit.codeBytes(ok.keys.code))
        typed.wipe()
        assertTrue("wiping the typed code leaves the keys' own", ok.keys.usable && !zero(CoreKit.codeBytes(ok.keys.code)))
        assertEquals(SetupAttempt.Opened.WrongCode, a.open(CoreKit.newCode()))
        assertEquals("a wrong code makes no keys", 2, made.size)
        // A marker that is gone: partial, and only the marker is written.
        rig.server.objects.remove("repo.json")
        assertEquals(CloudSetup.Probe.Partial, a.probe())
        assertEquals(CloudSetup.Created.Cancelled, a.writeMarker(ok.keys) { false })
        assertEquals(CloudSetup.Created.Done, a.writeMarker(ok.keys))
        assertEquals(listOf("k", "repo.json", "repo.json"), writes().map { it.key })
        // Someone's files: not empty, nothing made.
        rig.server.objects.clear()
        rig.server.objects["holiday.jpg"] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        assertEquals(CloudSetup.Probe.NotEmpty, a.probe())
        assertEquals(CloudSetup.Created.Occupied, a.create(a.newKeys()))
        // A key the bucket refuses: the same reason.
        val wrong = BucketCredentials(rig.server.credentials.keyId, "wrong" + "value")
        val refused = checkNotNull(setup().attempt(place, wrong) { false })
        val probed = refused.probe() as CloudSetup.Probe.Failed
        assertEquals((CloudSetup.probe(rig.s3(wrong)) as CloudSetup.Probe.Failed).why, probed.why)
        assertEquals(CloudWhy.WRONG_KEY, probed.why)
        val failed = refused.open(rig.code) as SetupAttempt.Opened.Failed
        assertEquals(CloudWhy.WRONG_KEY, failed.why)
        assertEquals(3, writes().size)
    }

    // ------------------------------------------------------------------------------------------- the client, the doors, the consent

    @Test
    fun anAttemptIsNullWhenTheHostMayNotReachThePlaceOrGivesADoorToAnother() {
        assertNull(setup(BucketDoors { _, _ -> null }).attempt(place, rig.server.credentials) { false })
        assertNull("a door to another bucket", setup(doors(bucket = { "other-bucket" })).attempt(place, rig.server.credentials) { false })
        val other = opened.single() as BucketGateway
        assertEquals("other-bucket", other.bucket)
        assertTrue("and that door was closed", runCatching { other.send(BucketCall("GET", "x")) }.exceptionOrNull() != null)
        assertNull("a door to another host", setup(doors(host = { "localhost" })).attempt(place, rig.server.credentials) { false })
        val elsewhere = opened.last() as BucketGateway
        assertEquals("localhost", elsewhere.host)
        assertTrue("and that door was closed", runCatching { elsewhere.send(BucketCall("GET", "x")) }.exceptionOrNull() != null)
        assertTrue(rig.server.requests.isEmpty())
    }

    @Test
    fun cancellingOneAttemptLeavesAnotherOfTheSameSetupAnswering() {
        val setup = setup()
        val first = attempt(setup)
        val second = attempt(setup)
        assertEquals("a door of its own for each attempt", 2, opened.size)
        assertNotSame(opened[0], opened[1])
        first.cancel()
        assertTrue("the cancelled one asks nothing more", first.probe() is CloudSetup.Probe.Failed)
        assertTrue(rig.server.requests.isEmpty())
        assertEquals(CloudSetup.Probe.New, second.probe())
    }

    @Test
    fun everyRequestOfAnAttemptAsksTheHostsConsentForExactlyItsPlaceEvenThroughADoorThatDoesNot() {
        val a = attempt(setup(doors(asks = false)))
        assertEquals(CloudSetup.Probe.New, a.probe())
        val requests = rig.server.requests.size
        assertTrue(requests > 0)
        assertEquals("asked before each request, for this host and bucket only", List(requests) { place.host to place.bucket }, asked)
        allowed = false
        val refused = a.probe() as CloudSetup.Probe.Failed
        assertEquals(CloudWhy.NOT_ALLOWED, refused.why)
        assertEquals("no request once the consent is withdrawn", requests, rig.server.requests.size)
    }

    @Test
    fun anAttemptsClientTriesFiveTimesAndWritesToTheHostsLog() {
        rig.server.inject(times = 100, fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "0"))) { true }
        assertTrue(attempt().probe() is CloudSetup.Probe.Failed)
        assertEquals(5, rig.server.requests.size)
        assertTrue(log.lines.toString(), log.lines.any { it.startsWith("exec: GET failed for good") && it.endsWith("tries=5") })
    }

    // -------------------------------------------------------------------------------------------------------------- keeping

    @Test
    fun keepSavesTheKeyIdTheApplicationKeyTheCodeTheMasterAndThePlace() {
        val a = attempt()
        val keys = a.newKeys()
        save("cloud:old/place/", CloudRepo.newMaster())
        a.keep(keys)
        val saved = checkNotNull(CloudSecrets(File(keep, "cloud-secrets.bin"), wrap).load())
        assertEquals(rig.server.credentials.keyId, saved.keyId)
        assertEquals(rig.server.credentials.secret, saved.secret)
        assertEquals(keys.code.text, saved.code.text)
        assertArrayEquals(CoreKit.masterOf(keys), saved.master)
        assertEquals(place.targetId, saved.targetId)
        assertTrue("the keys are the caller's to discard", keys.usable)
    }

    @Test
    fun keysThatWereDiscardedAreNeverKeptOverTheSavedOnes() {
        val a = attempt()
        save(place.targetId, rig.master)
        val before = File(keep, "cloud-secrets.bin").readBytes()
        val keys = a.newKeys().also { it.discard() }
        try {
            a.keep(keys)
            fail("discarded keys are an IOException")
        } catch (_: IOException) {
        }
        assertArrayEquals("the saved secrets are as they were", before, File(keep, "cloud-secrets.bin").readBytes())
    }

    @Test
    fun aSealThatFailsThrowsAnIOExceptionKeepsNothingAndWipesWhatItWasGiven() {
        val given = ArrayList<ByteArray>()
        val failing = object : SecretWrap {
            override fun seal(plain: ByteArray, ad: ByteArray): ByteArray {
                given += plain
                throw ProviderException("keystore")
            }

            override fun open(sealed: ByteArray, ad: ByteArray): ByteArray = wrap.open(sealed, ad)
        }
        val a = attempt(setup(wrap = failing))
        val keys = a.newKeys()
        try {
            a.keep(keys)
            fail("a failed seal is an IOException")
        } catch (_: IOException) {
        }
        assertFalse(File(keep, "cloud-secrets.bin").exists())
        assertTrue("the plain secrets handed to the seal were zeroed", given.single().let(::zero))
        assertTrue(keys.usable)
        assertSame(keys, made.single())
    }
}

package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The setup form's steps against a bucket: look first, make a repository only in an empty folder, never write over what is there. */
class CloudSetupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rig by lazy { CloudRig(tmp.newFolder()) }

    @After
    fun stop() = rig.close()

    private fun puts() = rig.server.requests.filter { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" }

    @Test
    fun anEmptyFolderIsNewAndProbingWritesNothing() {
        assertEquals(CloudSetup.Probe.New, CloudSetup.probe(rig.s3()))
        assertTrue(puts().isEmpty())
    }

    @Test
    fun aPhoneClockAnHourOffDoesNotStopTheLookAtTheBucket() {
        rig.server.maxSkewMs = 15 * 60_000L
        rig.clockOffsetMs = -3_600_000L
        assertEquals(CloudSetup.Probe.New, CloudSetup.probe(rig.s3()))
        assertTrue(puts().isEmpty())
    }

    @Test
    fun aMissingBucketIsToldFromTheFirstRequestNotFromAHead() {
        rig.server.inject(times = 5, fault = Fault.Status(404, "NoSuchBucket", "The specified bucket does not exist")) { it.method == "GET" }
        val failed = CloudSetup.probe(rig.s3()) as CloudSetup.Probe.Failed
        assertEquals(CloudWhy.NO_BUCKET, failed.why)
        assertTrue("no HEAD of the bucket is made any more", rig.server.requests.none { it.method == "HEAD" && it.key.isEmpty() })
    }

    @Test
    fun aFolderWithOtherFilesButNoMarkerIsNotEmptyAndNothingIsMadeThere() {
        rig.server.objects["o/" + "a".repeat(64)] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        assertEquals(CloudSetup.Probe.NotEmpty, CloudSetup.probe(rig.s3()))
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), rig.code, rig.master))
        assertTrue(puts().isEmpty())
        // Only the user's own photos in the bucket root are just as much "not empty".
        rig.server.objects.clear()
        rig.server.objects["holiday.jpg"] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        assertEquals(CloudSetup.Probe.NotEmpty, CloudSetup.probe(rig.s3()))
    }

    @Test
    fun aFolderMadeInTheProvidersWebPageIsEmptyAndABzEmptyThatHoldsBytesIsAFile() {
        for (placeholder in listOf("phone/.bzEmpty", "phone/")) {
            val r = CloudRig(tmp.newFolder(), prefix = "phone/")
            try {
                r.server.objects[placeholder] = FakeS3Server.Stored(ByteArray(0), emptyMap())
                assertEquals(placeholder, CloudSetup.Probe.New, CloudSetup.probe(r.s3()))
                assertEquals(placeholder, CloudSetup.Created.Done, CloudSetup.create(r.s3(), r.code, r.master))
                assertTrue(placeholder, r.server.objects.containsKey("phone/k") && r.server.objects.containsKey("phone/repo.json"))
                assertTrue("the placeholder is left as it was", r.server.objects.containsKey(placeholder))
                assertTrue("and it does not hide the repository now", CloudSetup.probe(r.s3()) is CloudSetup.Probe.Existing)
            } finally {
                r.close()
            }
        }
        val r = CloudRig(tmp.newFolder(), prefix = "phone/")
        try {
            r.server.objects["phone/.bzEmpty"] = FakeS3Server.Stored(ByteArray(5), emptyMap())
            assertEquals("a file that happens to be called that", CloudSetup.Probe.NotEmpty, CloudSetup.probe(r.s3()))
            assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(r.s3(), r.code, r.master))
            r.server.objects["phone/.bzEmpty"] = FakeS3Server.Stored(ByteArray(0), emptyMap())
            r.server.objects["phone/holiday.jpg"] = FakeS3Server.Stored(ByteArray(5), emptyMap())
            assertEquals("a placeholder next to a real file does not make the folder empty", CloudSetup.Probe.NotEmpty, CloudSetup.probe(r.s3()))
            // A placeholder does not use up the two names that are looked at: a key object and files behind it are still seen.
            r.server.objects.remove("phone/holiday.jpg")
            r.server.objects["phone/k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(r.code, r.master), emptyMap())
            r.server.objects["phone/o/" + "a".repeat(64)] = FakeS3Server.Stored(ByteArray(5), emptyMap())
            assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(r.s3(), r.code, r.master))
        } finally {
            r.close()
        }
    }

    @Test
    fun aKeyObjectWithoutAUsableMarkerIsPartialWhateverElseTheFolderHoldsAndAMarkerWithoutAKeyObjectIsNotEmpty() {
        rig.writeRepo()
        // repo.json deleted: k and the objects that were uploaded are still there (a new phone must not be told "this folder already holds files").
        rig.server.objects.remove("repo.json")
        rig.server.objects["o/" + "a".repeat(64)] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        assertEquals(CloudSetup.Probe.Partial, CloudSetup.probe(rig.s3()))
        for (text in listOf("not json", "{\"gcb\":1}", "{\"gcb\":\"1\",\"check\":\"x\"}")) {
            rig.server.objects["repo.json"] = FakeS3Server.Stored(text.toByteArray(), emptyMap())
            assertEquals(text, CloudSetup.Probe.Partial, CloudSetup.probe(rig.s3()))
        }
        assertTrue(puts().isEmpty())
        // A damaged marker and no key object: not ours.
        rig.server.objects.remove("k")
        assertEquals(CloudSetup.Probe.NotEmpty, CloudSetup.probe(rig.s3()))
        // A newer version is refused whatever else is in the file.
        rig.server.objects["repo.json"] = FakeS3Server.Stored("{\"gcb\":2}".toByteArray(), emptyMap())
        assertEquals(CloudWhy.NEWER_FORMAT, (CloudSetup.probe(rig.s3()) as CloudSetup.Probe.Failed).why)
    }

    @Test
    fun writingTheMarkerWritesOnlyRepoJsonAndLeavesAGoodOneAlone() {
        rig.writeRepo()
        rig.server.objects.remove("repo.json")
        rig.server.objects["o/" + "a".repeat(64)] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        assertEquals(CloudSetup.Created.Done, CloudSetup.writeMarker(rig.s3(), rig.code, rig.master))
        assertEquals(listOf("repo.json"), puts().map { it.key })
        assertEquals(CloudRepo.check(rig.code), CloudRepo.parseRepo(rig.objectBytes("repo.json"))!!.check)
        assertEquals(CloudSetup.Created.Done, CloudSetup.writeMarker(rig.s3(), rig.code, rig.master))
        assertEquals("a marker that is good is not written over", 1, puts().size)
        assertEquals(CloudSetup.Created.EmptyKey, CloudSetup.writeMarker(rig.s3(), rig.code, ByteArray(32)))
        assertEquals(CloudSetup.Created.Cancelled, run { rig.server.objects.remove("repo.json"); CloudSetup.writeMarker(rig.s3(), rig.code, rig.master, live = { false }) })
    }

    @Test
    fun aKeyObjectOrMarkerFarOverTheSizeOfOneIsNotACouldNotReachAndIsNotAskedForAgain() {
        rig.server.objects["k"] = FakeS3Server.Stored(ByteArray(10_000), emptyMap())
        val probe = CloudSetup.probe(rig.s3())
        assertEquals(CloudWhy.BAD_REPOSITORY, (probe as CloudSetup.Probe.Failed).why)
        assertEquals("read once, not tried five times", 1, rig.server.requests("GET", "k").size)
        // The same for opening it with a code, and for making a repository beside it.
        assertEquals(CloudWhy.BAD_REPOSITORY, (CloudSetup.open(rig.s3(), rig.code) as CloudSetup.Opened.Failed).why)
        assertTrue(puts().isEmpty())
        // A marker that large is a damaged marker: next to a good key object it is a setup to finish.
        rig.server.objects.clear()
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, rig.master), emptyMap())
        rig.server.objects["repo.json"] = FakeS3Server.Stored(ByteArray(10_000) { '{'.code.toByte() }, emptyMap())
        assertEquals(CloudSetup.Probe.Partial, CloudSetup.probe(rig.s3()))
    }

    @Test
    fun aRepositoryWithItsMarkerIsExistingAndAKeyObjectAloneIsPartial() {
        rig.writeRepo()
        assertEquals(CloudSetup.Probe.Existing(CloudRepo.check(rig.code)), CloudSetup.probe(rig.s3()))
        rig.server.objects.remove("repo.json")
        assertEquals(CloudSetup.Probe.Partial, CloudSetup.probe(rig.s3()))
        rig.server.objects.remove("k")
        rig.server.objects["x/" + "0".repeat(32)] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        assertEquals("data without a marker or a key", CloudSetup.Probe.NotEmpty, CloudSetup.probe(rig.s3()))
    }

    @Test
    fun aRepoJsonOfANewerFormatIsRefusedAndOneThatIsNotOursIsNotEmpty() {
        rig.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":2,"check":"x"}""".toByteArray(), emptyMap())
        val probe = CloudSetup.probe(rig.s3()) as CloudSetup.Probe.Failed
        assertEquals(CloudWhy.NEWER_FORMAT, probe.why)
        rig.server.objects["repo.json"] = FakeS3Server.Stored("hello".toByteArray(), emptyMap())
        assertEquals(CloudSetup.Probe.NotEmpty, CloudSetup.probe(rig.s3()))
    }

    @Test
    fun creatingWritesTheKeyObjectReadsItBackAndThenTheMarkerLast() {
        assertEquals(CloudSetup.Created.Done, CloudSetup.create(rig.s3(), rig.code, rig.master))
        assertArrayEquals(rig.master, CloudRepo.unwrapMaster(rig.code, rig.objectBytes("k")))
        assertEquals(CloudRepo.check(rig.code), CloudRepo.parseRepo(rig.objectBytes("repo.json"))!!.check)
        val order = rig.server.requests.filter { it.method == "PUT" }.map { it.key }
        assertEquals(listOf("k", "repo.json"), order)
        val getK = rig.server.requests.indexOfFirst { it.method == "GET" && it.key == "k" }
        val putMarker = rig.server.requests.indexOfFirst { it.method == "PUT" && it.key == "repo.json" }
        assertTrue("k was read back before repo.json was written", getK in 0 until putMarker)
    }

    @Test
    fun aKeyObjectThatCannotBeReadBackStopsSetupBeforeTheMarker() {
        // The write was acknowledged and the object is not there when asked for: nothing is built on it.
        rig.server.inject(times = 1, fault = Fault.Status(404, "NoSuchKey")) { it.method == "GET" && it.key == "k" }
        val result = CloudSetup.create(rig.s3(), rig.code, rig.master)
        assertTrue(result is CloudSetup.Created.Failed)
        assertFalse(rig.server.objects.containsKey("repo.json"))
    }

    @Test
    fun aKeyObjectThatIsNotOursIsNeverWrittenOverAndNoMarkerIsMade() {
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, CloudRepo.newMaster()), emptyMap())
        val before = rig.objectBytes("k")
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), rig.code, rig.master))
        assertArrayEquals(before, rig.objectBytes("k"))
        assertFalse(rig.server.objects.containsKey("repo.json"))
    }

    @Test
    fun aHalfMadeSetupIsFinishedOnlyWithItsOwnCodeAndAnotherCodeIsOccupied() {
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, rig.master), emptyMap())
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), CloudCode.generate(), rig.master))
        assertFalse(rig.server.objects.containsKey("repo.json"))
        assertEquals(CloudSetup.Created.Done, CloudSetup.create(rig.s3(), rig.code, rig.master))
        assertTrue(rig.server.objects.containsKey("repo.json"))
    }

    @Test
    fun aMarkerThatAppearedBetweenTheProbeAndTheWriteIsNeverWrittenOver() {
        rig.writeRepo()
        val before = rig.objectBytes("repo.json")
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), CloudCode.generate(), CloudRepo.newMaster()))
        assertArrayEquals(before, rig.objectBytes("repo.json"))
        assertTrue(puts().isEmpty())
    }

    @Test
    fun aRepositoryThatIsThisOneAlreadyIsDoneAndNeverAFolderThatIsNotEmptyAnyMore() {
        // A setup whose keep on the phone failed leaves the key object and the marker: Create again with the same code and key finds its own work.
        assertEquals(CloudSetup.Created.Done, CloudSetup.create(rig.s3(), rig.code, rig.master))
        val written = puts().size
        assertEquals("the same code and key: done, nothing is written again", CloudSetup.Created.Done, CloudSetup.create(rig.s3(), rig.code, rig.master))
        assertEquals(written, puts().size)
        // Another code, or a key the key object does not open to, is somebody else's.
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), CloudCode.generate(), rig.master))
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), rig.code, CloudRepo.newMaster()))
        // A marker for this code in front of a key object of another key: not this repository.
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, CloudRepo.newMaster()), emptyMap())
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), rig.code, rig.master))
        // A marker of another code in front of a key object that opens to this key is not this repository's marker either: nothing is decided from the key object alone.
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, rig.master), emptyMap())
        rig.server.objects["repo.json"] = FakeS3Server.Stored(CloudRepo.repoJson(CloudCode.generate()), emptyMap())
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), rig.code, rig.master))
        // And a marker for this code with no key object at all is not either.
        rig.server.objects["repo.json"] = FakeS3Server.Stored(CloudRepo.repoJson(rig.code), emptyMap())
        rig.server.objects.remove("k")
        assertEquals(CloudSetup.Created.Occupied, CloudSetup.create(rig.s3(), rig.code, rig.master))
    }

    @Test
    fun aMarkerThatSaysItIsNewerIsRefusedByEveryStepOfTheSetupWhateverItsSpelling() {
        rig.writeRepo()
        for ((what, text) in listOf("a byte-order mark" to "\uFEFF{\"gcb\":2}", "a key twice" to """{"gcb":2,"gcb":2}""", "past Int" to """{"gcb":3000000000}""", "past Long" to """{"gcb":99999999999999999999}""", "a text" to """{"gcb":"2"}""")) {
            rig.server.objects["repo.json"] = FakeS3Server.Stored(text.toByteArray(), emptyMap())
            assertEquals(what, CloudWhy.NEWER_FORMAT, (CloudSetup.probe(rig.s3()) as CloudSetup.Probe.Failed).why)
            assertEquals(what, CloudWhy.NEWER_FORMAT, (CloudSetup.writeMarker(rig.s3(), rig.code, rig.master) as CloudSetup.Created.Failed).why)
            assertEquals(what, CloudWhy.NEWER_FORMAT, (CloudSetup.create(rig.s3(), rig.code, rig.master) as CloudSetup.Created.Failed).why)
            assertArrayEquals(what, text.toByteArray(), rig.objectBytes("repo.json"))
        }
        assertTrue(puts().isEmpty())
    }

    @Test
    fun theRecoveryCodeOpensTheRepositoryAndOnlyTheKeyObjectDecides() {
        rig.writeRepo()
        val ok = CloudSetup.open(rig.s3(), rig.code) as CloudSetup.Opened.Ok
        assertArrayEquals(rig.master, ok.master)
        // A wrong code: the key object does not open.
        assertEquals(CloudSetup.Opened.WrongCode, CloudSetup.open(rig.s3(), CloudCode.generate()))
        // A repo.json whose check was changed does not lock the owner out of a backup their code opens.
        rig.server.objects["repo.json"] = FakeS3Server.Stored("""{"gcb":1,"check":"changed"}""".toByteArray(), emptyMap())
        assertTrue(CloudSetup.open(rig.s3(), rig.code) is CloudSetup.Opened.Ok)
        // A key object of another code does not open, whatever repo.json says.
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(CloudCode.generate(), rig.master), emptyMap())
        assertEquals(CloudSetup.Opened.WrongCode, CloudSetup.open(rig.s3(), rig.code))
        // A half-made repository has no marker: its key object alone is tried.
        rig.server.objects.remove("repo.json")
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, rig.master), emptyMap())
        assertTrue(CloudSetup.open(rig.s3(), rig.code) is CloudSetup.Opened.Ok)
    }

    @Test
    fun aKeyThatMayNotListOrAnUnknownBucketComesBackAsWhatIsWrong() {
        val wrong = rig.s3(BucketCredentials("WRONGKEYID000001", "wrong" + "secretvalue"))
        assertEquals(CloudWhy.WRONG_KEY, (CloudSetup.probe(wrong) as CloudSetup.Probe.Failed).why)
        assertTrue(rig.server.requests.none { it.method == "PUT" })
    }
}

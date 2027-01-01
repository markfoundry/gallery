package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import java.io.File
import java.io.InterruptedIOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class S3ClientTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rig by lazy { CloudRig(tmp.newFolder(), prefix = "pre/") }
    private val s3 get() = rig.s3()

    @After
    fun stop() = rig.close()

    @Test
    fun aBucketThatEncryptsWithAKeyOfItsOwnAnswersAnEtagThatIsNotTheMd5AndNothingIsFailedForIt() {
        // Each sign alone is enough (a provider may send only one of them).
        val signs = listOf(
            mapOf("x-amz-server-side-encryption" to "aws:kms"),
            mapOf("x-amz-server-side-encryption" to "aws:kms:dsse"),
            mapOf("x-amz-server-side-encryption-aws-kms-key-id" to "arn:aws:kms:eu-central-1:000000000000:key/example"),
            mapOf("x-amz-server-side-encryption-customer-algorithm" to "AES256"),
            mapOf("x-amz-server-side-encryption-customer-key-md5" to "AAAAAAAAAAAAAAAAAAAAAA=="),
        )
        for (sign in signs) {
            rig.server.requests.clear()
            rig.server.encryptionHeaders = sign
            val bytes = ByteArray(1000) { it.toByte() }
            s3.put("o/kms", bytes)
            assertArrayEquals("$sign", bytes, s3.get("o/kms"))
            // A part of a multipart upload too: its ETag goes into the completion as it came.
            val upload = s3.createUpload("o/big", emptyMap())
            val etag = s3.uploadPart("o/big", upload, 1, bytes, bytes.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(bytes))
            assertTrue("$sign", etag.isNotEmpty())
            assertEquals("$sign: no retry for an ETag that cannot be compared", 1, rig.server.requests("PUT").count { it.has("partNumber") })
            assertEquals("$sign", 1, rig.server.requests("PUT").count { it.key == "pre/o/kms" })
        }
    }

    @Test
    fun anEtagThatIsAnMd5StaysComparedWhenTheBucketOnlyUsesItsOwnPlainEncryption() {
        // SSE-S3 (AES256) keeps the ETag an MD5 of the bytes: a wrong one is still an error.
        rig.server.encryptionHeaders = mapOf("x-amz-server-side-encryption" to "AES256")
        rig.server.storesWrong = true
        try {
            s3.put("o/plain", ByteArray(10))
            fail("a wrong ETag was believed")
        } catch (e: S3Error) {
            assertEquals("ChecksumMismatch", e.code)
        }
    }

    @Test
    fun anEtagThatIsAnMd5ButTheWrongOneIsStillAnErrorWhenTheBucketIsNotEncrypted() {
        rig.server.storesWrong = true
        try {
            s3.put("o/bad", ByteArray(10))
            fail("a wrong ETag was believed")
        } catch (e: S3Error) {
            assertEquals("ChecksumMismatch", e.code)
        }
        assertEquals("asked for again five times before it was given up", 5, rig.server.requests("PUT", "pre/o/bad").size)
    }

    @Test
    fun oneBadAnswerIsAskedForAgainInsideTheRequestAndTheCallSucceeds() {
        rig.server.storesWrongCount = 1
        val bytes = ByteArray(50) { 7 }
        s3.put("o/once", bytes)
        assertEquals(2, rig.server.requests("PUT").count { it.key == "pre/o/once" })
        assertArrayEquals(bytes, s3.get("o/once"))
        // A part: the same, so one bad answer does not fail the whole file.
        val upload = s3.createUpload("o/parts", emptyMap())
        rig.server.storesWrongCount = 1
        val etag = s3.uploadPart("o/parts", upload, 1, bytes, bytes.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(bytes))
        assertEquals(2, rig.server.requests("PUT").count { it.has("partNumber") })
        val md5 = java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        assertEquals("\"$md5\"", etag)
    }

    @Test
    fun aProvidersEtagThatIsNotTheMd5ButStoredTheRightBytesIsAcceptedAndNotComparedAgain() {
        // A provider whose ETag is 32 hex characters and is not the MD5 (the form is not documented for every provider): every PUT would fail five times.
        rig.server.wrongEtags = true
        val bytes = ByteArray(50) { 7 }
        val s3 = s3
        s3.put("o/first", bytes)
        assertEquals("the first answer of that form is an error and the write is asked for again; the same bytes with the same ETag again are the provider's own form", 2, rig.server.requests("PUT").count { it.key == "pre/o/first" })
        assertEquals("one HEAD, on the second answer only: the length is right", 1, rig.server.requests("HEAD").count { it.key == "pre/o/first" })
        assertFalse("not compared again in this run", s3.etagsComparable)
        s3.put("o/second", bytes)
        assertEquals("no HEAD to ask any more", 0, rig.server.requests("HEAD").count { it.key == "pre/o/second" })
        assertArrayEquals(bytes, s3.get("o/second"))
        // A part: asked once about its size, never again.
        val big = ByteArray(80) { 9 }
        val upload = s3.createUpload("o/big", emptyMap())
        s3.uploadPart("o/big", upload, 1, big, big.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(big))
        assertEquals("a part is sent once: the comparison is off", 1, rig.server.requests("PUT").count { it.has("partNumber") })
    }

    @Test
    fun aFirstBigFileOfARunWithAnEtagThatIsNotTheMd5IsAskedAboutItsPartOnceAndThenUploads() {
        rig.server.wrongEtags = true
        val s3 = s3
        val part = ByteArray(80) { 3 }
        val upload = s3.createUpload("o/big", emptyMap())
        assertTrue(s3.etagsComparable)
        s3.uploadPart("o/big", upload, 1, part, part.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(part))
        s3.uploadPart("o/big", upload, 2, part, part.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(part))
        assertEquals("a part's size is read from the listing of parts, once, on the second answer", 1, rig.server.requests("GET").count { it.has("part-number-marker") })
        assertEquals("the first part twice (the first answer of that form is asked for again), the second once", 3, rig.server.requests("PUT").count { it.has("partNumber") })
        assertFalse(s3.etagsComparable)
    }

    @Test
    fun aListingOfPartsThatIgnoresTheMarkerAndNamesAnotherPartIsNotTakenForTheSizeOfThisOne() {
        val s3 = s3
        val upload = s3.createUpload("o/big", emptyMap())
        val one = ByteArray(80) { 1 }
        s3.uploadPart("o/big", upload, 1, one, one.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(one)) // the right ETag: no question asked
        rig.server.wrongEtags = true
        rig.server.listPartsFromStart = true
        val two = ByteArray(80) { 2 }
        // The listing answers about part 1 (80 bytes, as long as this one): it is not an answer about part 2.
        try {
            s3.uploadPart("o/big", upload, 2, two, two.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(two))
            fail("a size that belongs to another part was believed")
        } catch (e: S3Error) {
            assertEquals("ChecksumMismatch", e.code)
        }
        assertTrue(s3.etagsComparable)
    }

    @Test
    fun theFirstBytesOfAnObjectAreOnlyReadFromA206ThatNamesThem() {
        val bytes = ByteArray(5000) { (it % 251).toByte() }
        rig.server.objects["pre/o/big"] = FakeS3Server.Stored(bytes, emptyMap())
        rig.server.objects["pre/o/small"] = FakeS3Server.Stored(ByteArray(100), emptyMap())
        assertArrayEquals(bytes.copyOf(2088), s3.firstBytes("o/big", 2088))
        assertNull("shorter than asked: not an original of ours", s3.firstBytes("o/small", 2088))
        assertNull("not there", s3.firstBytes("o/none", 2088))
        // A server that ignores Range sends the whole object with a 200: nothing is taken from that, and no one reads a whole video to find out.
        rig.server.ignoresRange = true
        assertNull(s3.firstBytes("o/big", 2088))
        // A 206 for another range than the one asked for is not the first bytes either, whatever its length.
        rig.server.ignoresRange = false
        rig.server.rangeShift = 3
        assertNull(s3.firstBytes("o/big", 2088))
    }

    @Test
    fun aBitFlippedOnTheWayWithTheLengthKeptIsAskedForAgainAndTheRightWriteIsTheOneBelieved() {
        rig.server.flipsBitCount = 1
        val bytes = ByteArray(50) { 7 }
        val s3 = s3
        s3.put("o/flip", bytes)
        assertEquals("the flipped write was not accepted for its length", 2, rig.server.requests("PUT").count { it.key == "pre/o/flip" })
        assertEquals("no question about the length was needed", 0, rig.server.requests("HEAD").size)
        assertTrue("one flip does not make the provider's ETag one that is not compared", s3.etagsComparable)
        assertArrayEquals(bytes, s3.get("o/flip"))
        // A part: the same.
        val upload = s3.createUpload("o/parts", emptyMap())
        rig.server.flipsBitCount = 1
        s3.uploadPart("o/parts", upload, 1, bytes, bytes.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(bytes))
        assertEquals(2, rig.server.requests("PUT").count { it.has("partNumber") })
        assertTrue(s3.etagsComparable)
        // And a later write that is damaged is still caught: the check was never switched off.
        rig.server.flipsBitCount = 1
        s3.put("o/flip2", bytes)
        assertEquals(2, rig.server.requests("PUT").count { it.key == "pre/o/flip2" })
    }

    @Test
    fun aBitFlipThatKeepsHappeningInAnotherPlaceEachTimeEndsTheRunAfterTheLastTryAndNeverSwitchesTheCheckOff() {
        rig.server.flipsBit = true
        val s3 = s3
        try {
            s3.put("o/flips", ByteArray(50) { 7 })
            fail("a damaged write was believed for its length")
        } catch (e: CloudUnavailable) {
            assertEquals(CloudWhy.UNVERIFIABLE_ETAG, e.why)
            assertEquals("ChecksumMismatch", (e.cause as S3Error).code)
        }
        assertTrue(s3.etagsComparable)
        assertEquals("asked for again five times before it was given up", 5, rig.server.requests("PUT").count { it.key == "pre/o/flips" })
        assertEquals("a different ETag each time is no provider's form: the length is asked once, after the last try and not before", 1, rig.server.requests("HEAD").size)
        assertEquals("and it is the one that tells", 5, rig.server.requests.indexOfFirst { it.method == "HEAD" })
    }

    @Test
    fun aProviderWhoseEtagIsAnotherOneEveryTimeForTheSameBytesEndsTheRunWithOwnWordsAfterTheLastTryOfThePlainWriteAndOfAPart() {
        rig.server.randomEtags = true
        val s3 = s3
        val bytes = ByteArray(50) { 7 }
        try {
            s3.put("o/random", bytes)
            fail("an ETag that tells nothing was believed")
        } catch (e: CloudUnavailable) {
            assertEquals(CloudWhy.UNVERIFIABLE_ETAG, e.why)
        }
        assertEquals(5, rig.server.requests("PUT").count { it.key == "pre/o/random" })
        assertEquals("the stored length was asked once", 1, rig.server.requests("HEAD").count { it.key == "pre/o/random" })
        assertTrue("never the same twice, so never a form of its own: the comparison stays", s3.etagsComparable)
        // A part: the same, with its size read from the listing of parts, once.
        val upload = s3.createUpload("o/big", emptyMap())
        try {
            s3.uploadPart("o/big", upload, 1, bytes, bytes.size, com.markfoundry.sealedbucket.net.SigV4.sha256Hex(bytes))
            fail("an ETag that tells nothing was believed for a part")
        } catch (e: CloudUnavailable) {
            assertEquals(CloudWhy.UNVERIFIABLE_ETAG, e.why)
        }
        assertEquals(5, rig.server.requests("PUT").count { it.has("partNumber") })
        assertEquals(1, rig.server.requests("GET").count { it.has("part-number-marker") })
    }

    @Test
    fun aWriteThatKeptFailingForAnotherReasonNeverEndsTheRunEvenWhenAnObjectOfTheRightLengthIsThere() {
        val bytes = ByteArray(50) { 7 }
        // The same name was written well before (the right length is held), and now every try is refused by the server.
        rig.server.objects["pre/o/there"] = FakeS3Server.Stored(bytes, emptyMap())
        rig.server.inject(times = 100, fault = Fault.Status(500, "InternalError", "try again")) { it.method == "PUT" && it.key == "pre/o/there" }
        try {
            s3.put("o/there", bytes)
            fail("a refused write was believed")
        } catch (e: S3Error) {
            assertEquals("InternalError", e.code)
        }
        assertEquals("no question about the length for an error that is not a checksum's", 0, rig.server.requests("HEAD").size)
    }

    @Test
    fun aWrongLengthAfterTheLastTryIsOnlyThatFilesFailureAndNeverEndsTheRun() {
        rig.server.storesWrong = true
        try {
            s3.put("o/short", ByteArray(50) { 7 })
            fail("a wrong write was believed")
        } catch (e: S3Error) {
            assertEquals("ChecksumMismatch", e.code)
        }
        // The same wrong answer comes back each time, so the length is asked on every repeat (four times) and once more after the last try: and it is always wrong.
        assertEquals(5, rig.server.requests("HEAD").size)
    }

    @Test
    fun aSingleWrongEtagAmongRightOnesIsAskedForAgainAndNotTakenForAProvidersForm() {
        rig.server.wrongEtagCount = 1
        val bytes = ByteArray(50) { 7 }
        val s3 = s3
        s3.put("o/one", bytes)
        assertEquals("one wrong ETag among right ones: asked again, and the right one is believed", 2, rig.server.requests("PUT").count { it.key == "pre/o/one" })
        assertTrue(s3.etagsComparable)
        assertEquals(0, rig.server.requests("HEAD").size)
    }

    @Test
    fun aMismatchWhoseStoredLengthIsWrongIsStillRetriedAndTheComparisonStaysOn() {
        rig.server.storesWrongCount = 1
        val s3 = s3
        s3.put("o/once", ByteArray(50) { 7 })
        assertTrue("a real bad write does not switch the check off", s3.etagsComparable)
        assertEquals(2, rig.server.requests("PUT").count { it.key == "pre/o/once" })
    }

    @Test
    fun answersWithAWrongChecksumDoNotCountAsAConnectionThatKeepsFailing() {
        rig.server.storesWrong = true
        val client = s3
        repeat(4) {
            try {
                client.put("o/bad$it", ByteArray(10))
                fail("a wrong ETag was believed")
            } catch (_: S3Error) {
            }
        }
        // The target ends a run after three failed requests in a row: a bucket that answers, even wrongly, is reachable.
        assertEquals(0, client.failedInARow)
    }

    @Test
    fun aPageThatSaysMoreFollowAndGivesNoTokenIsMarkedUnfinished() {
        for (n in 1..5) rig.server.objects["pre/q/$n"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(ByteArray(1), emptyMap())
        val whole = rig.s3().list("q/")
        assertEquals(5, whole.objects.size)
        assertEquals(null, whole.next)
        assertEquals(false, whole.unfinished)
        rig.server.listPageSize = 2
        val first = rig.s3().list("q/")
        assertEquals(2, first.objects.size)
        assertEquals(false, first.unfinished)
        assertEquals(true, first.next != null)
        rig.server.listDropsToken = true
        val cut = rig.s3().list("q/")
        assertEquals(2, cut.objects.size)
        assertEquals(null, cut.next)
        assertEquals("more follow, and nothing to ask for them with", true, cut.unfinished)
    }

    @Test
    fun aWholeListingIsNeverMadeFromAPageThatSaysMoreFollowAndGivesNoToken() {
        for (n in 1..5) rig.server.objects["pre/q/$n"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(ByteArray(1), emptyMap())
        rig.server.listPageSize = 2
        assertEquals("small pages with their tokens are read to the end", 5, rig.s3().listAll("q/").size)
        rig.server.listDropsToken = true
        noWholeList()
    }

    private fun noWholeList() {
        try {
            rig.s3().listAll("q/")
            fail("a short list was handed out as the whole one")
        } catch (e: InterruptedIOException) {
            throw AssertionError("a failure of the listing, not a stop", e)
        } catch (e: S3Error) {
            throw AssertionError("the bucket answered: the listing itself is what failed", e)
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun anEmptyTokenIsNoTokenAndIsNeverSentBack() {
        for (n in 1..5) rig.server.objects["pre/q/$n"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(ByteArray(1), emptyMap())
        rig.server.listPageSize = 2
        rig.server.listEmptyToken = true
        val page = rig.s3().list("q/")
        assertEquals(null, page.next)
        assertEquals(true, page.unfinished)
        rig.server.requests.clear()
        noWholeList()
        assertEquals("one page asked, and no empty token sent back", 1, rig.server.requests.size)
    }

    @Test
    fun aWholeListingThatGoesRoundOrNeverEndsIsGivenUp() {
        for (n in 1..5) rig.server.objects["pre/q/$n"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(ByteArray(1), emptyMap())
        // Every page is the first one, with the same token: the second time the token comes the listing is given up.
        rig.server.listPageSize = 2
        rig.server.listGoesRound = true
        rig.server.requests.clear()
        noWholeList()
        assertEquals(2, rig.server.requests.size)
        // Empty pages, each with a new token: given up at the cap.
        rig.server.listGoesRound = false
        rig.server.listEmptyForever = true
        rig.server.requests.clear()
        noWholeList()
        assertEquals(CoreKit.MAX_WHOLE_LIST_PAGES, rig.server.requests.size)
    }

    @Test
    fun aListingPagesThroughEveryObjectUnderAPrefixAndHandsBackKeysWithoutIt() {
        for (n in 1..25) rig.server.objects["pre/o/%03d".format(n)] = FakeS3Server.Stored(ByteArray(n), emptyMap())
        rig.server.objects["pre/x/other"] = FakeS3Server.Stored(ByteArray(1), emptyMap())
        rig.server.objects["elsewhere/o/zzz"] = FakeS3Server.Stored(ByteArray(1), emptyMap())
        val page = s3.list("o/", maxKeys = 10)
        assertEquals(10, page.objects.size)
        assertEquals("o/001", page.objects.first().key)
        assertTrue(page.next != null)
        val all = s3.listAll("o/")
        assertEquals(25, all.size)
        assertEquals(25L, all.last().size)
    }

    @Test
    fun aKeyWithSymbolsInItSurvivesTheXmlOfAListing() {
        rig.server.objects["pre/o/a&b<c>"] = FakeS3Server.Stored(ByteArray(3), emptyMap())
        assertEquals("o/a&b<c>", s3.listAll("o/").single().key)
    }

    @Test
    fun aCompleteThatAnswers200WithAnErrorInTheBodyIsAnError() {
        val id = s3.createUpload("o/x", emptyMap())
        rig.server.uploads.getValue(id).parts[1] = ByteArray(10)
        rig.server.inject(times = 100, fault = Fault.Status(200, "InternalError", "try again")) { it.method == "POST" && it.has("uploadId") }
        try {
            s3.complete("o/x", id, listOf(1 to "\"x\""))
            fail("a 200 with an Error in it was taken as done")
        } catch (e: S3Error) {
            assertEquals("InternalError", e.code)
        }
        assertEquals("an error that may pass is asked for again, five times in all", 5, rig.server.requests("POST").count { it.has("uploadId") })
    }

    @Test
    fun theKeyOfAnObjectInAMissingBucketIsToldFromAMissingObject() {
        assertNull(s3.head("o/nothing"))
        assertNull(s3.get("o/nothing"))
        rig.server.inject(fault = Fault.Status(404, "NoSuchBucket", "gone")) { it.method == "GET" }
        try {
            s3.get("o/nothing")
            fail("a missing bucket was taken for a missing object")
        } catch (e: S3Error) {
            assertEquals("NoSuchBucket", e.code)
        }
    }

    @Test
    fun aRangedGetReturnsOnlyTheWindow() {
        rig.server.objects["pre/o/r"] = FakeS3Server.Stored(ByteArray(1000) { it.toByte() }, emptyMap())
        assertArrayEquals(ByteArray(10) { (100 + it).toByte() }, s3.get("o/r", 100L..109L))
    }

    @Test
    fun aStopDuringTheBackOffEndsTheWaitAtOnce() {
        rig.server.inject(times = 100, fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "60"))) { true }
        var slept = 0L
        val client = S3Client(rig.gateway(), "pre/", stop = { slept >= 400 }, sleep = { slept += it })
        try {
            client.head("o/x")
            fail("expected a stop")
        } catch (_: InterruptedIOException) {
        }
        assertTrue("slept $slept ms of 60,000", slept in 400..600)
        assertEquals(1, rig.server.requests.size)
    }

    @Test
    fun theLastSlowDownARequestGetsStillHoldsBackTheNextOne() {
        rig.server.inject(times = 5, fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "30"))) { it.key == "pre/o/x" }
        val client = rig.s3()
        try {
            client.head("o/x")
            fail("expected an error")
        } catch (e: S3Error) {
            assertEquals(503, e.status)
        }
        assertEquals("four waits between five tries", 4 * 30_000L, rig.sleeps.sum())
        client.put("o/y", ByteArray(10))
        // The fifth answer asked for 30 s too: another upload's request waits it out instead of running into it.
        assertTrue("waited ${rig.sleeps.sum() - 120_000} ms", rig.sleeps.sum() - 120_000 in 29_000..30_000)
    }

    /** What a client logs while [block] runs on it, one message each (the app's log writes each as it is). */
    private fun logged(block: (S3Client) -> Unit): List<String> {
        val log = RecordingLog()
        block(rig.s3(log = log))
        return log.lines
    }

    @Test
    fun everyRetryIsLoggedWithItsStatusAndNumberAndNothingThatNamesTheBucketTheKeyOrTheAddress() {
        rig.server.inject(times = 100, fault = Fault.Status(500, "InternalError", "a message that names the bucket")) { true }
        val lines = logged { client ->
            try {
                client.head("o/secret-name")
                fail("expected an error")
            } catch (_: S3Error) {
            }
        }
        assertEquals(
            listOf(
                "exec: HEAD will be tried again, status=500, retry 1 of 5, waiting 1 s",
                "exec: HEAD will be tried again, status=500, retry 2 of 5, waiting 2 s",
                "exec: HEAD will be tried again, status=500, retry 3 of 5, waiting 4 s",
                "exec: HEAD will be tried again, status=500, retry 4 of 5, waiting 8 s",
                "exec: HEAD failed for good, status=500, tries=5",
            ),
            lines,
        )
        for (private in listOf("secret-name", "pre/", "127.0.0.1", "InternalError", "names the bucket", rig.server.bucket)) assertFalse(private, lines.joinToString().contains(private))
    }

    @Test
    fun aConnectionThatKeepsDroppingIsLoggedByTheClassOfWhatBrokeAndNotItsText() {
        rig.server.inject(times = 100, fault = Fault.Drop) { true }
        val lines = logged { client ->
            try {
                client.head("o/x")
                fail("expected an error")
            } catch (_: com.markfoundry.sealedbucket.net.NetError) {
            }
        }
        assertEquals(5, lines.size)
        assertTrue(lines.first(), Regex("""exec: HEAD will be tried again, error=Unreachable cause=\w+, retry 1 of 5, waiting 1 s""").matches(lines.first()))
        assertTrue(lines.last(), Regex("""exec: HEAD failed for good, error=Unreachable cause=\w+, tries=5""").matches(lines.last()))
        assertFalse(lines.joinToString(), lines.joinToString().contains("127.0.0.1"))
    }

    @Test
    fun theBackOffIsOneTwoFourEightSecondsAndFiveTriesAreMade() {
        rig.server.inject(times = 100, fault = Fault.Status(500, "InternalError")) { true }
        try {
            s3.head("o/x")
            fail("expected an error")
        } catch (e: S3Error) {
            assertEquals(500, e.status)
        }
        assertEquals(5, rig.server.requests.size)
        assertEquals(1000L + 2000 + 4000 + 8000, rig.sleeps.sum())
    }

    @Test
    fun aRefusalIsNotRetried() {
        rig.server.inject(times = 100, fault = Fault.Status(403, "AccessDenied")) { true }
        try {
            s3.head("o/x")
            fail("expected an error")
        } catch (e: S3Error) {
            assertEquals(403, e.status)
        }
        assertEquals(1, rig.server.requests.size)
        assertEquals(0, rig.sleeps.size)
    }

    @Test
    fun anAbortOfAnUploadThatIsGoneIsFine() {
        s3.abort("o/x", "no-such-upload")
    }

    @Test
    fun theRetryLinesNameWhatBrokeWithAFixedWordNotAClassNameThatAReleaseBuildRenames() {
        // Run from kotlin/transport-jdk: the client lives in the core, the sibling module.
        val file = File("../core/src/main/kotlin/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt")
        assertTrue("the client is read where it is", file.isFile)
        val source = file.readText()
        assertTrue(source.contains("""is NetError.Unreachable -> "Unreachable""""))
        assertFalse("the app's own classes are renamed in a release build", source.contains("error=${'$'}{e.javaClass"))
    }
}

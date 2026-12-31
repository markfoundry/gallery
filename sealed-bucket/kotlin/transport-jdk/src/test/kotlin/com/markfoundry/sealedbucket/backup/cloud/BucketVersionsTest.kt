package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.FakeS3Server.Versioning
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the purge and a removal ask of a bucket beyond a backup's requests (spec/CLOUD_DELETE.md sections 2.1 and 6.2): its own clock, the versions of a name,
 * the one erase and the copy back, against the signature-checking fake in each of the three ways a provider keeps versions.
 */
class BucketVersionsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val id = "ab".repeat(32)

    @After
    fun stop() = rig.close()

    @Test
    fun theBucketsClockIsTheDateOfItsLatestAnswerPlusTheTimeSinceAndNothingBeforeOne() {
        var elapsed = 5_000L
        val clock = BucketClock { elapsed }
        assertNull("no answer yet: no clock, never the phone's", clock.nowMs())
        val s3 = S3Client(rig.gateway(), "", clock = clock)
        rig.server.clockMs = { 1_900_000_000_000L }
        s3.list("", maxKeys = 1)
        assertEquals(1_900_000_000_000L, clock.nowMs())
        elapsed += 90_000
        assertEquals("the time since counts, asleep or not", 1_900_000_090_000L, clock.nowMs())
        // An answer that is an error carries the time too; one with no Date leaves the clock as it was.
        rig.server.clockMs = { 1_900_000_500_000L }
        assertNull(s3.get("o/nothing"))
        assertEquals(1_900_000_500_000L, clock.nowMs())
        rig.server.answersDate = false
        elapsed += 1_000
        s3.list("", maxKeys = 1)
        assertEquals(1_900_000_501_000L, clock.nowMs())
    }

    @Test
    fun anHttpDateIsReadInItsThreeFormsAndNothingElseIs() {
        val at = 784_111_777_000L
        assertEquals(at, BucketClock.httpDate("Sun, 06 Nov 1994 08:49:37 GMT"))
        assertEquals("a day in one digit, as some servers write it", at, BucketClock.httpDate("Sun, 6 Nov 1994 08:49:37 GMT"))
        assertEquals(at, BucketClock.httpDate("Sunday, 06-Nov-94 08:49:37 GMT"))
        assertEquals(at, BucketClock.httpDate("Sun Nov  6 08:49:37 1994"))
        for (bad in listOf("", "yesterday", "1994-11-06T08:49:37Z", "784111777")) assertNull(bad, BucketClock.httpDate(bad))
    }

    @Test
    fun aListingAndAHeadGiveTheProvidersLastModifiedTime() {
        rig.server.clockMs = { 1_800_000_123_456L }
        rig.s3().put("t/$id", ByteArray(40))
        assertEquals(1_800_000_123_456L, rig.s3().list("t/").objects.single().modifiedMs)
        assertEquals("a HEAD has whole seconds", 1_800_000_123_000L, rig.s3().head("t/$id")!!.modifiedMs)
    }

    @Test
    fun aBucketWithoutVersionsSaysSoOrAnswersOneVersionWithNoId() {
        rig.s3().put("o/$id", ByteArray(40))
        rig.server.versioning = Versioning.NOT_IMPLEMENTED
        assertNull(rig.s3().versions("o/$id"))
        rig.server.versioning = Versioning.OFF
        val one = rig.s3().versions("o/$id")!!.getValue("o/$id").single()
        // The id is kept as listed: it is what an erase must name once the bucket keeps versions, and it says the object has no id of its own.
        assertEquals(listOf("null", true, false, true), listOf(one.id, one.unversioned, one.marker, one.latest))
        assertTrue(rig.s3().erase(ErasableKind.ORIGINAL, id, one.id))
        assertEquals("null", rig.server.requests("DELETE").last().param("versionId"))
        assertFalse(rig.server.objects.containsKey("o/$id"))
        assertTrue("gone already is done", rig.s3().erase(ErasableKind.ORIGINAL, id, null))
    }

    @Test
    fun aBucketWithVersionsKeepsEveryWriteAHideIsAMarkerAndOnlyAnEraseByVersionRemoves() {
        rig.server.versioning = Versioning.ON
        var at = 1_000_000L
        rig.server.clockMs = { at }
        val s3 = rig.s3()
        s3.put("o/$id", ByteArray(40) { 1 })
        at = 3_000_000L
        s3.put("o/$id", ByteArray(40) { 2 })
        s3.put("o/${id}0", ByteArray(40) { 9 })
        var v = s3.versions("o/$id")!!
        assertEquals("the prefix names more than one object: the caller keeps the name it asked for", setOf("o/$id", "o/${id}0"), v.keys)
        assertEquals(listOf(3_000_000L, 1_000_000L), v.getValue("o/$id").map { it.modifiedMs })
        // A delete by name hides: the bytes stay, a marker is the latest.
        at = 5_000_000L
        assertTrue(s3.erase(ErasableKind.ORIGINAL, id, null))
        assertNull(s3.head("o/$id"))
        v = s3.versions("o/$id")!!
        assertEquals(listOf(true, false, false), v.getValue("o/$id").map { it.marker })
        assertTrue(v.getValue("o/$id").first().latest)
        // A copy back of a data version makes the name readable again.
        s3.copyBack(id, v.getValue("o/$id").last().id!!)
        assertEquals(1, s3.get("o/$id")!![0].toInt())
        // Each version erased by its id, the marker too: nothing is left.
        for (x in s3.versions("o/$id")!!.getValue("o/$id")) assertTrue(s3.erase(ErasableKind.ORIGINAL, id, x.id))
        assertNull(s3.versions("o/$id")!!["o/$id"])
        assertNull(s3.head("o/$id"))
        assertEquals("the other object was never named", 9, s3.get("o/${id}0")!![0].toInt())
    }

    @Test
    fun aKeyThatMayNotEraseIsToldSoAndNothingChanges() {
        rig.server.versioning = Versioning.ON
        val s3 = rig.s3()
        s3.put("t/$id", ByteArray(40))
        rig.server.canEraseVersions = false
        val version = s3.versions("t/$id")!!.getValue("t/$id").single().id
        assertFalse(s3.erase(ErasableKind.THUMB, id, version))
        assertEquals(1, s3.versions("t/$id")!!.getValue("t/$id").size)
        rig.server.canDeleteByName = false
        assertFalse(s3.erase(ErasableKind.THUMB, id, null))
        assertTrue(rig.server.objects.containsKey("t/$id"))
    }

    @Test
    fun aVersionListingInPagesIsReadToItsEnd() {
        rig.server.versioning = Versioning.ON
        val s3 = rig.s3()
        repeat(5) { s3.put("t/$id", ByteArray(40) { _ -> it.toByte() }) }
        rig.server.versionsPageSize = 2
        assertEquals(5, s3.versions("t/")!!.getValue("t/$id").size)
        assertEquals(3, rig.server.requests.count { it.has("versions") })
    }

    @Test
    fun anEraseCanNameNothingButAnOriginalOrAThumbnailOfAnId() {
        for (bad in listOf("", "k", "../k", "AB".repeat(32), "ab".repeat(31), "ab".repeat(32) + "/x", "ab".repeat(31) + "g1", "repo.json")) {
            assertThrows(bad, IllegalArgumentException::class.java) { rig.s3().erase(ErasableKind.ORIGINAL, bad, null) }
            assertThrows(bad, IllegalArgumentException::class.java) { Purge.name(ErasableKind.THUMB, bad) }
        }
        assertEquals("o/$id", Purge.name(ErasableKind.ORIGINAL, id))
        assertEquals("t/$id", Purge.name(ErasableKind.THUMB, id))
        assertEquals("no request was made for a name that is not one", 0, rig.server.requests.count { it.method == "DELETE" })
        assertEquals(setOf("repo.json", "k"), rig.server.objects.keys.toSet())
    }

    @Test
    fun aCopyIsAllowedOnlyFromThisVeryBucket() {
        val door = rig.gateway()
        for (source in listOf("/another-bucket/o/$id?versionId=v1", "another/o/$id", "/${rig.server.bucket}x/o/$id")) {
            assertThrows(source, com.markfoundry.sealedbucket.net.NetError.BadRequestHeader::class.java) {
                door.send(com.markfoundry.sealedbucket.net.BucketCall("PUT", "o/$id", headers = mapOf("x-amz-copy-source" to source)))
            }
        }
        assertEquals("none of them was sent", 0, rig.server.requests.size)
    }
}

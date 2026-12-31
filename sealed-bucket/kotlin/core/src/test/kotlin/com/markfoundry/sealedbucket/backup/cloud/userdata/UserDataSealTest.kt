package com.markfoundry.sealedbucket.backup.cloud.userdata

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.S3Client
import com.markfoundry.sealedbucket.backup.cloud.S3Object
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat as OracleFormat
import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudSeal as OracleSeal
import com.markfoundry.sealedbucket.oracle.backup.cloud.SealedBucketInternal as OracleInternal
import java.io.File
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Kind 6, a batch of user data (docs/USER_DATA_SYNC.md section 2): the container only. The round trip, the limits, and what is refused. */
class UserDataSealTest {
    private val rnd = Random(6)
    private fun bytes(n: Int) = ByteArray(n).also(rnd::nextBytes)
    private val master = bytes(32)
    private val name = "00112233445566778899aabbccddeeff"
    private val other = "ffeeddccbbaa99887766554433221100"
    private val chunk = 1 shl 16

    private fun refused(what: String, block: () -> Unit) {
        try {
            block()
            fail("$what was opened")
        } catch (_: CloudCryptoException) {
        }
    }

    @Test
    fun kindSixIsASmallKindOfSixtyFourKibChunksWithTheHeaderEveryObjectHas() {
        assertEquals(6, CloudFormat.KIND_USER_DATA)
        assertEquals(16, CloudFormat.chunkLog2(CloudFormat.KIND_USER_DATA))
        assertEquals(CloudFormat.HEADER, CloudFormat.dataStart(CloudFormat.KIND_USER_DATA))
        val header = CloudFormat.header(CloudFormat.KIND_USER_DATA, ByteArray(16) { 9 })
        assertArrayEquals(byteArrayOf(0x47, 0x43, 0x42, 1, 6, 16, 0, 0) + ByteArray(16) { 9 }, header)
        // The first kind the format does not have is 7.
        try {
            CloudFormat.chunkLog2(7)
            fail("kind 7 has an exponent")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aBatchRoundTripsAtEverySizeAroundAChunkAndWeighsWhatTheSpecSays() {
        for (size in listOf(0, 1, chunk - 1, chunk, chunk + 1, 2 * chunk, 3 * chunk + 7)) {
            val plain = bytes(size)
            val sealed = UserDataSeal.seal(master, name, plain)
            assertEquals("size $size", CloudFormat.objectLength(CloudFormat.KIND_USER_DATA, size.toLong()), sealed.size.toLong())
            assertEquals(6, sealed[4].toInt())
            assertArrayEquals("size $size", plain, UserDataSeal.open(master, name, sealed))
        }
    }

    @Test
    @OptIn(OracleInternal::class)
    fun theOldJcaCodeAndTheRustLayerSealAndOpenEachOthersBatches() {
        val id = ByteArray(32).also { java.util.HexFormat.of().parseHex(name).copyInto(it) }
        val plain = bytes(chunk + 100)
        // Sealed by the oracle, opened by the package; and the other way round.
        val byOracle = OracleSeal.seal(master, OracleFormat.KIND_USER_DATA, id, plain)
        assertArrayEquals(plain, UserDataSeal.open(master, name, byOracle))
        assertArrayEquals(plain, OracleSeal.open(master, OracleFormat.KIND_USER_DATA, id, UserDataSeal.seal(master, name, plain)))
    }

    @Test
    fun aBatchOpensOnlyUnderItsOwnNameItsOwnKeyAndItsOwnKind() {
        val plain = bytes(1000)
        val sealed = UserDataSeal.seal(master, name, plain)
        refused("another name") { UserDataSeal.open(master, other, sealed) }
        refused("another key") { UserDataSeal.open(bytes(32), name, sealed) }
        val id = ByteArray(32).also { java.util.HexFormat.of().parseHex(name).copyInto(it) }
        // The same bytes are no segment, no thumbnail and no share manifest, and a segment is no batch.
        for (kind in listOf(CloudFormat.KIND_THUMB, CloudFormat.KIND_INDEX, CloudFormat.KIND_KEY, CloudFormat.KIND_SHARE)) {
            refused("opened as kind $kind") { CloudSeal.open(master, kind, id, sealed) }
            refused("kind $kind opened as a batch") { UserDataSeal.open(master, name, CloudSeal.seal(master, kind, id, plain)) }
        }
        // A header changed to say another kind, exponent, version or a reserved byte; a flipped byte; a cut object.
        for ((at, value) in listOf(3 to 2, 4 to 3, 4 to 7, 5 to 20, 6 to 1, 7 to 1)) {
            refused("header byte $at") { UserDataSeal.open(master, name, sealed.clone().also { it[at] = value.toByte() }) }
        }
        refused("a flipped byte") { UserDataSeal.open(master, name, sealed.clone().also { it[40] = (it[40].toInt() xor 1).toByte() }) }
        refused("cut short") { UserDataSeal.open(master, name, sealed.copyOf(sealed.size - 1)) }
        refused("only a header") { UserDataSeal.open(master, name, sealed.copyOf(24)) }
    }

    @Test
    fun aNameIsThirtyTwoLowerCaseHexCharactersAndNothingElseIsSealedOrOpened() {
        assertTrue(UserDataSeal.isName(name))
        for (bad in listOf("", name.dropLast(1), name + "0", name.uppercase(), name.replace('0', 'g'), "$name.tmp", "o/$name".take(32), " ".repeat(32))) {
            assertFalse(bad, UserDataSeal.isName(bad))
            refused("the name '$bad'") { UserDataSeal.open(master, bad, ByteArray(100)) }
            refused("sealing under '$bad'") { UserDataSeal.seal(master, bad, ByteArray(1)) }
        }
    }

    @Test
    fun aBatchLongerThanTheLimitIsNeitherSealedNorOpened() {
        assertEquals(1024 * 1024, UserDataSeal.MAX_PLAIN)
        assertEquals(24L + 1024 * 1024 + 16 * 16, UserDataSeal.MAX_OBJECT)
        val most = bytes(UserDataSeal.MAX_PLAIN)
        assertEquals(UserDataSeal.MAX_PLAIN, UserDataSeal.open(master, name, UserDataSeal.seal(master, name, most)).size)
        try {
            UserDataSeal.seal(master, name, ByteArray(UserDataSeal.MAX_PLAIN + 1))
            fail("a batch over the limit was sealed")
        } catch (_: IllegalArgumentException) {
        }
        // One byte over, sealed by the general call: it is a good object of kind 6, and it is refused for its length alone.
        val id = ByteArray(32).also { java.util.HexFormat.of().parseHex(name).copyInto(it) }
        refused("one byte over") { UserDataSeal.open(master, name, CloudSeal.seal(master, CloudFormat.KIND_USER_DATA, id, ByteArray(UserDataSeal.MAX_PLAIN + 1))) }
    }

    @Test
    fun theListingIsSortedIntoWhatMayBeFetchedAndWhatIsLeftBeforeAnyRequest() {
        val good = CloudFormat.objectLength(CloudFormat.KIND_USER_DATA, 500)
        val listed = listOf(
            UserDataListed(name, good),
            UserDataListed(other, UserDataSeal.MAX_OBJECT),
            UserDataListed("aa".repeat(16), UserDataSeal.MAX_OBJECT + 1), // too long
            UserDataListed("bb".repeat(16), 30), // shorter than a header and a tag
            UserDataListed("cc".repeat(16), 24L + 65536 + 16 + 16), // a full chunk and an empty one: no writer makes this length
            UserDataListed("o/" + "dd".repeat(32), good), // another repository's object, in a folder named u
            UserDataListed(".bzEmpty", 0),
            UserDataListed(name.uppercase(), good),
        )
        val plan = UserDataLook.plan(listed)
        assertEquals(listOf(name, other), plan.fetch.map { it.name })
        assertEquals(1, plan.health.tooLong)
        assertEquals(2, plan.health.unreadable)
        assertEquals(3, plan.health.strays)
        assertFalse(plan.health.cut)
        assertFalse(plan.health.complete)
        // Strays alone are not damage: they are someone else's.
        assertTrue(UserDataLook.plan(listed.takeLast(3)).health.complete)
        assertTrue(UserDataHealth().complete)
    }

    @Test
    fun aLengthNoBatchCanHaveIsUnreadableWithoutAFetch() {
        // 24 + 16 is an empty batch; one byte less has no tag; a full chunk followed by an empty one is not a length a writer makes.
        assertEquals(1, UserDataLook.plan(listOf(UserDataListed(name, 24L + 16))).fetch.size)
        for (bad in listOf(0L, 24L, 24L + 15, 24L + 65536 + 16 + 16)) {
            val plan = UserDataLook.plan(listOf(UserDataListed(name, bad)))
            assertEquals("length $bad", 0, plan.fetch.size)
            assertEquals("length $bad", 1, plan.health.unreadable)
        }
    }

    @Test
    fun aListingPastTheLimitIsCutAndSaysSo() {
        val good = CloudFormat.objectLength(CloudFormat.KIND_USER_DATA, 10)
        val many = (0..UserDataSeal.MAX_LISTED + 4).map { UserDataListed("%032x".format(it), good) } + UserDataListed("stray", 1)
        val plan = UserDataLook.plan(many)
        assertEquals(UserDataSeal.MAX_LISTED, plan.fetch.size)
        assertEquals("the first names in the provider's order", "%032x".format(0), plan.fetch.first().name)
        assertTrue(plan.health.cut)
        assertEquals("a stray past the limit is still a stray", 1, plan.health.strays)
        assertFalse(UserDataLook.plan(many.take(UserDataSeal.MAX_LISTED)).health.cut)
    }

    /** A bucket's listing of `u/` as pages: [keys] in order, [per] to a page, tokens "t1", "t2" ... Counts the requests. */
    private class Pager(private val keys: List<Pair<String, Long>>, private val per: Int = 1000, private val tokenOf: (Int) -> String = { "t$it" }) {
        var requests = 0
        val asked = ArrayList<Int>()

        fun list(maxKeys: Int, token: String?): S3Client.Page {
            requests++
            asked += maxKeys
            val from = if (token == null) 0 else token.removePrefix("t").toIntOrNull()?.times(per) ?: 0
            val to = minOf(keys.size, from + per)
            return S3Client.Page(keys.subList(from, to).map { S3Object(it.first, it.second) }, if (to < keys.size) tokenOf(to / per) else null)
        }
    }

    private val good = CloudFormat.objectLength(CloudFormat.KIND_USER_DATA, 10)

    @Test
    fun aListingIsReadAPageAtATimeAndSortedAsTheWholeListIs() {
        val keys = (0 until 2_500).map { "u/%032x".format(it) to good } + listOf("u/readme.txt" to 5L, "u/" + "ab".repeat(16) to UserDataSeal.MAX_OBJECT + 1)
        val pager = Pager(keys.sortedBy { it.first })
        val plan = UserDataLook.look(pager::list)
        assertEquals(3, pager.requests)
        assertTrue("a thousand names are asked for at a time", pager.asked.all { it == 1000 })
        assertEquals(2_500, plan.fetch.size)
        assertEquals(UserDataHealth(tooLong = 1, strays = 1), plan.health)
        // A key that is not under u/ at all (a provider that ignores the prefix) is a stray, never a batch.
        val odd = UserDataLook.look(Pager(listOf("x/%032x".format(1) to good, "%032x".format(2) to good, "u/%032x".format(3) to good))::list)
        assertEquals(listOf("%032x".format(3)), odd.fetch.map { it.name })
        assertEquals(2, odd.health.strays)
    }

    @Test
    fun aFolderOfTwentyThousandStraysEndsTheListingAndTheReadSaysItWasCut() {
        // 25,000 names that are no batch's, then real batches that sort after them: the listing stops at 20,000 names, twenty requests.
        val keys = (0 until 25_000).map { "u/%05d.junk".format(it) to 1L } + (0 until 3).map { "u/%032x".format(0xa0 + it) to good }
        val pager = Pager(keys)
        val plan = UserDataLook.look(pager::list)
        assertEquals(UserDataSeal.MAX_NAMES / UserDataSeal.LIST_PAGE, pager.requests)
        assertEquals(20, pager.requests)
        assertEquals(UserDataSeal.MAX_NAMES, plan.health.strays)
        assertTrue(plan.health.cut)
        assertFalse("a cut read is not a whole one", plan.health.complete)
        assertEquals(0, plan.fetch.size)
        // The whole list given at once is cut at the same place: strays count toward the limit on names.
        val whole = UserDataLook.plan(keys.map { UserDataListed(it.first.removePrefix("u/"), it.second) })
        assertEquals(UserDataSeal.MAX_NAMES, whole.health.strays)
        assertTrue(whole.health.cut)
        assertEquals(0, whole.fetch.size)
        // Exactly at the limit, with nothing after it, is not cut.
        val just = UserDataLook.look(Pager(keys.take(UserDataSeal.MAX_NAMES))::list)
        assertFalse(just.health.cut)
        assertTrue(just.health.complete)
    }

    @Test
    fun aListingThatDoesNotEndAsOneDoesIsCutWhateverTheBucketSends() {
        val keys = (0 until 5_000).map { "u/%032x".format(it) to good }
        // Pages of one name: the requests stop at the limit on pages.
        val drip = Pager(keys, per = 1)
        val dripped = UserDataLook.look(drip::list)
        assertEquals(UserDataSeal.MAX_LIST_PAGES, drip.requests)
        assertEquals(UserDataSeal.MAX_LIST_PAGES, dripped.fetch.size)
        assertTrue(dripped.health.cut)
        // The same token again: the second page is the last one asked for.
        val loop = Pager(keys, tokenOf = { "t1" })
        assertTrue(UserDataLook.look(loop::list).health.cut)
        assertEquals(2, loop.requests)
        // A token too long to be one.
        val long = Pager(keys, tokenOf = { "t".repeat(UserDataSeal.MAX_TOKEN + 1) })
        assertTrue(UserDataLook.look(long::list).health.cut)
        assertEquals(1, long.requests)
        // A page that says more follow and gives no token for them: what came is taken, and the read is not a whole one.
        val dropped = UserDataLook.look { _, _ -> S3Client.Page(keys.take(3).map { S3Object(it.first, it.second) }, null, unfinished = true) }
        assertEquals(3, dropped.fetch.size)
        assertTrue(dropped.health.cut)
        assertFalse(dropped.health.complete)
        // Exactly the limit of names, and a provider that still gives a token for an empty page after them: called cut, the safe side.
        val full = Pager((0 until UserDataSeal.MAX_NAMES).map { "u/%05d.junk".format(it) to 1L } + listOf("u/zz" to 1L))
        assertTrue(UserDataLook.look { n, t -> full.list(n, t).let { p -> if (p.next == null) S3Client.Page(emptyList(), null) else p } }.health.cut)
        // A page that holds more than was asked for: only the thousand asked for are read.
        val fat = UserDataLook.look { _, _ -> S3Client.Page(keys.map { S3Object(it.first, it.second) }, null) }
        assertEquals(1000, fat.fetch.size)
        assertTrue(fat.health.cut)
    }

    @Test
    fun aBatchIsFetchedWithTheLimitOfABatchAndOnlyUnderABatchsName() {
        val asked = ArrayList<Pair<String, Int>>()
        val bytes = UserDataLook.fetch(name) { key, limit -> asked += key to limit; byteArrayOf(1) }
        assertArrayEquals(byteArrayOf(1), bytes)
        assertEquals(listOf("u/$name" to UserDataSeal.MAX_OBJECT.toInt()), asked)
        assertTrue("far under the client's own 64 MiB", UserDataSeal.MAX_OBJECT < 2 * 1024 * 1024)
        assertEquals(null, UserDataLook.fetch(name) { _, _ -> null })
        refused("a fetch of a stray") { UserDataLook.fetch("readme.txt") { _, _ -> fail("asked for"); null } }
        refused("a fetch of another folder") { UserDataLook.fetch("../x/$name") { _, _ -> fail("asked for"); null } }
    }

    @Test
    fun damageUnderTheUserDataIsNeverTheHealthOfTheListOfPhotos() {
        // Two unrelated values: a `u/` that cannot be read leaves the photo list complete, so it pauses no purge and no Free up space.
        assertFalse(UserDataHealth(unreadable = 3, tooLong = 1, cut = true).complete)
        assertFalse(LibraryHealth().damaged)
        assertFalse(LibraryHealth::class.java.isAssignableFrom(UserDataHealth::class.java) || UserDataHealth::class.java.isAssignableFrom(LibraryHealth::class.java))
        assertTrue(LibraryHealth::class.java.declaredFields.none { it.type == UserDataHealth::class.java })
        assertTrue(UserDataHealth::class.java.declaredFields.none { it.type == LibraryHealth::class.java })
    }

    @Test
    fun nothingElseInThePackageNamesTheUserDataYet() {
        // Slice 0 is the format layer only: no reader, writer, check or purge of the package may reach `u/` or kind 6. When a later slice adds a
        // caller, it adds it to this list on purpose.
        val roots = listOf("core", "transport-jdk", "rust-bridge").map { File("../$it/src/main/kotlin") }
        assertTrue("the sources are where this test looks", roots.all { it.isDirectory } && File(roots[0], "com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt").isFile)
        val naming = roots.flatMap { main ->
            main.walkTopDown().filter { it.isFile && it.extension == "kt" }
                .filter { f -> f.readText().let { "userdata" in it || "UserData" in it || "USER_DATA" in it || "\"u/\"" in it } }
                .map { main.parentFile.parentFile.parentFile.name + ":" + it.relativeTo(main).invariantSeparatorsPath.removePrefix("com/markfoundry/sealedbucket/backup/cloud/") }.toList()
        }.sorted()
        assertEquals(listOf("core:CloudFormat.kt", "core:userdata/UserDataSeal.kt"), naming)
    }
}

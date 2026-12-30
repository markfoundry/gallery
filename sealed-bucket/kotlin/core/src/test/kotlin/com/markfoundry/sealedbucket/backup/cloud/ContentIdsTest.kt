package com.markfoundry.sealedbucket.backup.cloud

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The packed map from a content hash to the objects that hold it (spec/DEDUP.md section 3). Hashes are made at runtime. */
class ContentIdsTest {
    private fun sha(text: String) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    @Test
    fun eachHashFindsItsObjectsSmallestIdFirstAndNothingElse() {
        val b = ContentIds.Builder()
        // More than the builder starts with, added out of order.
        for (i in 600 downTo 1) b.add(sha("file $i"), sha("id $i"), i.toLong())
        val twin = listOf(sha("id twin b"), sha("id twin a")).sorted()
        b.add(sha("file 7"), twin[1], 7)
        b.add(sha("file 7"), twin[0], 7)
        val map = b.build()
        assertEquals(602, map.size)
        for (i in listOf(1, 2, 300, 599, 600)) assertEquals(listOf(sha("id $i") to i.toLong()), map.holders(sha("file $i")))
        assertEquals("every holder of one content, by id", (twin + sha("id 7")).sorted().map { it to 7L }, map.holders(sha("file 7")))
        assertTrue(map.holders(sha("not there")).isEmpty())
    }

    @Test
    fun aHashOrAnIdThatIsNotLowerCaseHexOfThirtyTwoBytesIsLeftOutAndNeverMatches() {
        val b = ContentIds.Builder()
        b.add(sha("a").uppercase(), sha("id a"), 1)
        b.add(sha("b"), sha("id b").take(62), 1)
        b.add("", sha("id c"), 1)
        b.add(sha("d"), sha("id d"), 1)
        val map = b.build()
        assertEquals(1, map.size)
        assertTrue(map.holders(sha("a")).isEmpty() && map.holders(sha("a").uppercase()).isEmpty())
        assertTrue(map.holders(sha("b")).isEmpty())
        assertTrue(map.holders("").isEmpty())
        assertEquals(1, map.holders(sha("d")).size)
    }

    @Test
    fun anEmptyMapAnswersNothing() {
        assertTrue(ContentIds.Builder().build().holders(sha("x")).isEmpty())
    }
}

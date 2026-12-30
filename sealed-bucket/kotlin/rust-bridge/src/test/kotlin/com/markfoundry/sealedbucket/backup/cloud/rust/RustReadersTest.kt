package com.markfoundry.sealedbucket.backup.cloud.rust

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The readers' door: every field of an entry lands in its own place (each holds a value no other does), a segment comes back whole with its
 * numbers and its damage count, each header verdict is its own, and a text with no UTF-8 form is answered without crossing.
 */
class RustReadersTest {
    private val id = "0123456789abcdef".repeat(4)
    private val hash = "ab".repeat(32)

    private fun line(id: String = this.id) =
        """{"v":1,"id":"$id","n":"IMG_1.jpg","d":"DCIM/","m":"image/jpeg","s":11,"mod":22,"t":33,"w":44,"h":55,"p":true,"h256":"$hash","th":false,"at":66,"rb":true}"""

    private fun fields(e: RustReaders.Entry) =
        listOf(e.id, e.name, e.folder, e.mime, e.size, e.modifiedMs, e.takenMs, e.width, e.height, e.privateFolder, e.sha256, e.thumbnail, e.atMs, e.rebuilt)

    private val expected = listOf<Any?>(id, "IMG_1.jpg", "DCIM/", "image/jpeg", 11L, 22L, 33L, 44, 55, true, hash, false, 66L, true)

    @Test
    fun aLineCrossesWithEveryFieldInItsPlace() {
        val read = RustReaders.parseLine(line()) as RustReaders.Line.Ok
        assertEquals(expected, fields(read.entry))
        val flipped = RustReaders.parseLine(line().replace("\"p\":true", "\"p\":false").replace("\"th\":false", "\"th\":true").replace(",\"rb\":true", "")) as RustReaders.Line.Ok
        assertEquals(listOf(false, true, false), listOf(flipped.entry.privateFolder, flipped.entry.thumbnail, flipped.entry.rebuilt))
        val bare = (RustReaders.parseLine("""{"id":"$id","n":"a","s":0,"h256":null}""") as RustReaders.Line.Ok).entry
        assertEquals(listOf<Any?>("", "", 0L, 0L, 0L, 0, 0, false, null, false, 0L, false), fields(bare).drop(2))
        assertSame(RustReaders.Line.Newer, RustReaders.parseLine("""{"v":2,"id":5}"""))
        for (bad in listOf("not json", "", """{"id":"$id","n":"a"}""", """{"id":"$id","n":"\ud800","s":1}""")) assertSame(bad, RustReaders.Line.Damaged, RustReaders.parseLine(bad))
        assertSame("a lone surrogate has no UTF-8: damage, not an exception", RustReaders.Line.Damaged, RustReaders.parseLine("""{"id":"$id","n":"a""" + '\uD800' + """","s":1}"""))
        assertEquals("a pair is one character", "a😀", (RustReaders.parseLine("""{"id":"$id","n":"a😀","s":1}""") as RustReaders.Line.Ok).entry.name)
    }

    @Test
    fun aSegmentComesBackWholeWithItsNumbersAndItsDamage() {
        val other = "f".repeat(64)
        val plain = "{\"seg\":1,\"seq\":7,\"replaces\":[3,5]}\n${line()}\nnot json\n{\"v\":2}\n\n${line(other)}\n{\"id\":5}".toByteArray()
        val s = RustReaders.parseSegment(plain)!!
        assertEquals(listOf<Any>(7, listOf(3, 5), 2), listOf(s.seq, s.replaces, s.damaged))
        assertEquals(listOf(id, other), s.entries.map { it.id })
        assertEquals(expected, fields(s.entries[0]))
        for (bad in listOf("", "\n \n", "{\"seg\":1,\"seq\":0}", "not json\n{\"seg\":1,\"seq\":1}")) assertNull(bad, RustReaders.parseSegment(bad.toByteArray()))
        assertNull("not UTF-8", RustReaders.parseSegment("{\"seg\":1,\"seq\":1}\n".toByteArray() + byteArrayOf(0xC0.toByte(), 0x80.toByte())))
    }

    @Test
    fun eachHeaderVerdictIsItsOwn() {
        val salt = ByteArray(16) { (it + 1).toByte() }
        fun header(vararg head: Int) = ByteArray(8) { head[it].toByte() } + salt
        assertArrayEquals(salt, (RustReaders.parseHeader(header(0x47, 0x43, 0x42, 1, 3, 16, 0, 0), 3) as RustReaders.Header.Ok).salt)
        assertSame(RustReaders.Header.NotOurs, RustReaders.parseHeader(header(0x47, 0x43, 0x43, 1, 3, 16, 0, 0), 3))
        assertSame(RustReaders.Header.NotOurs, RustReaders.parseHeader(header(0x47, 0x43, 0x42, 1, 3, 16, 0, 0).copyOf(23), 3))
        assertSame(RustReaders.Header.OtherVersion, RustReaders.parseHeader(header(0x47, 0x43, 0x42, 2, 3, 16, 0, 0), 3))
        assertSame(RustReaders.Header.OtherKind, RustReaders.parseHeader(header(0x47, 0x43, 0x42, 1, 3, 16, 0, 0), 2))
        assertSame(RustReaders.Header.OtherKind, RustReaders.parseHeader(header(0x47, 0x43, 0x42, 1, 3, 16, 0, 1), 3))
        // A kind no byte holds is never read as the kind it would be cut to (257 is not 1).
        assertSame(RustReaders.Header.OtherKind, RustReaders.parseHeader(header(0x47, 0x43, 0x42, 1, 1, 20, 0, 0), 257))
        assertSame(RustReaders.Header.OtherKind, RustReaders.parseHeader(header(0x47, 0x43, 0x42, 1, 0xFF, 16, 0, 0), -1))
    }

    @Test
    fun aRangeOrAnAddressWithNoUtf8FormIsNo() {
        assertTrue(RustReaders.contentRangeIs("bytes 0-23/5000", 0, 23, 5000))
        assertTrue(RustReaders.contentRangeStarts("bytes 0-23/5000", 24, null))
        assertFalse(RustReaders.contentRangeStarts("bytes 0-23/5000", 24, 5001))
        assertFalse(RustReaders.contentRangeIs(null, 0, 23, 5000))
        assertFalse(RustReaders.contentRangeStarts(null, 24, null))
        assertFalse(RustReaders.contentRangeIs("bytes 0-23/5000\uD800", 0, 23, 5000))
        assertFalse(RustReaders.contentRangeStarts("bytes 0-23/5000\uDC00", 24, null))
        val name = "o/" + "a".repeat(32)
        assertTrue(RustReaders.isObjectUrl("https://h.example.org/b/$name?X-Amz-Signature=00", name))
        assertFalse(RustReaders.isObjectUrl("https://h.example.org/b\uD800/$name", name))
        assertFalse(RustReaders.isObjectUrl("https://h.example.org/b/$name", name + "\uD800"))
    }
}

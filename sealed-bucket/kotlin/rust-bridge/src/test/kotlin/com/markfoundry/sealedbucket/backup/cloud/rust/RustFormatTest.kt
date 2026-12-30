package com.markfoundry.sealedbucket.backup.cloud.rust

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The facade's own promises: the device self-test, the one gate it guards, the errors in this module's terms, and the handles' ends. */
class RustFormatTest {
    private val sample = RustFormat.SelfTestSample.COMMITTED

    private fun copy(
        code: String = sample.code,
        check: String = sample.check,
        wrapped: ByteArray = sample.wrapped,
        source: String = sample.source,
        size: Long = sample.size,
        id: String = sample.id,
    ) = RustFormat.SelfTestSample(code, check, wrapped, source, size, sample.modifiedMs, id)

    private fun refused(why: FormatRefusal.Why, block: () -> Unit) {
        try {
            block()
            fail("accepted")
        } catch (e: FormatRefusal) {
            assertEquals(why, e.why)
        }
    }

    @Test
    fun theCommittedSamplePassesTheSelfTest() = RustFormat.selfTest()

    @Test
    fun aLibraryThatGivesAnotherAnswerFailsTheSelfTest() {
        val flipped = sample.wrapped.copyOf().also { it[40] = (it[40].toInt() xor 1).toByte() }
        val other = sample.id.replaceRange(0, 2, if (sample.id.startsWith("00")) "01" else "00")
        for ((what, s) in listOf(
            "another check" to copy(check = sample.check.reversed()),
            "a changed key object" to copy(wrapped = flipped),
            "another id" to copy(id = other),
            "another size" to copy(size = sample.size + 1),
            "another source" to copy(source = sample.source + "x"),
        )) {
            try {
                RustFormat.selfTest(s)
                fail("$what passed the self-test")
            } catch (_: Exception) {
            }
        }
    }

    @Test
    fun theGateChecksOnceAndAFailureRefusesEveryCallAfter() {
        var runs = 0
        val failing = Gate {
            runs++
            throw IllegalStateException("another answer")
        }
        repeat(3) {
            try {
                failing.pass()
                fail("a failed self-test let a call through")
            } catch (_: FormatUnavailable) {
            }
        }
        assertEquals("the library is not tried again", 1, runs)
        var good = 0
        val passing = Gate { good++ }
        repeat(3) { passing.pass() }
        assertEquals(1, good)
    }

    @Test
    fun refusalsComeOutAsFormatRefusalsWithTheirReason() {
        val master = ByteArray(32) { (it + 1).toByte() }
        val id = ByteArray(32) { 7 }
        val sealed = RustFormat.sealObject(master, 2, id, "x".toByteArray(), null)
        refused(FormatRefusal.Why.TAG) { RustFormat.openObject(master, 2, id, sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }) }
        refused(FormatRefusal.Why.REFUSED) { RustFormat.sealObject(master, 2, ByteArray(31), "x".toByteArray(), null) }
        refused(FormatRefusal.Why.REFUSED) { RustFormat.sealObject(master, 2, id, "x".toByteArray(), "{}".toByteArray()) }
        try {
            RustFormat.sealObject(master, 300, id, "x".toByteArray(), null)
            fail("a kind past a byte crossed")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aSealerTakesAtMostOneChunkAPushAndEndsAtItsFirstRefusal() {
        val master = ByteArray(32) { 3 }
        val id = ByteArray(32) { 4 }
        RustFormat.sealer(master, 1, id, "{}".toByteArray(), null).use { s ->
            assertTrue("the header and block come with the first push", s.push(ByteArray(RustFormat.Sealer.MAX_PUSH)).size >= 2088)
            refused(FormatRefusal.Why.REFUSED) { s.push(ByteArray(RustFormat.Sealer.MAX_PUSH + 1)) }
            refused(FormatRefusal.Why.REFUSED) { s.finish() }
        }
    }

    @Test
    fun keysOpenAChunkOfWhatASealerMadeAndRefuseEverythingOnceClosed() {
        val master = ByteArray(32) { 9 }
        val id = ByteArray(32) { 1 }
        val sealed = RustFormat.sealer(master, 2, id, null, 5).use { it.push("thumb".toByteArray()) + it.finish() }
        val keys = RustFormat.keys(master)
        assertArrayEquals("thumb".toByteArray(), keys.openChunk(2, id, sealed.copyOf(24), 5, 0, sealed.copyOfRange(24, sealed.size)))
        keys.close()
        keys.close()
        try {
            keys.openChunk(2, id, sealed.copyOf(24), 5, 0, sealed.copyOfRange(24, sealed.size))
            fail("closed keys opened a chunk")
        } catch (_: Exception) {
        }
    }
}

package com.markfoundry.sealedbucket.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.InternalException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

/**
 * A library that cannot be used (no JNA in the build, a library that does not load, a self-test with another answer, a panic inside) is
 * [FormatUnavailable] from every door of the module, never an Error, a crash or a refusal that reads as a wrong key.
 */
@OptIn(GateForTests::class)
class RustFormatUnusableTest {
    private val master = ByteArray(32) { (it + 1).toByte() }
    private val id = ByteArray(32) { 7 }

    private fun unavailable(what: String, kind: String, block: () -> Any?) {
        try {
            block()
            fail("$what was answered")
        } catch (e: FormatUnavailable) {
            assertEquals(what, kind, RustFormat.kindOf(e))
        }
    }

    /** Every facade of the module, each asked once: made with the library working, so only the gate can refuse them. */
    private fun everyDoor(): List<Pair<String, () -> Any?>> {
        val sealed = RustFormat.sealObject(master, 2, id, byteArrayOf(1, 2, 3), null)
        val code = RustCode.random()
        val keyObject = RustFormat.sealKeyObject(code, master)
        val keys = RustFormat.keys(master)
        val shares = RustShare.sharesKey(master)
        val box = RustShare.seal(shares, id, byteArrayOf(4))
        return listOf(
            "RustCode.parse" to { RustCode.parse("0000-0000-0000-0000-0000-0000-0000-0000") },
            "RustCode.random" to { RustCode.random() },
            "RustSigner.sign" to { RustSigner.sign("id", "key", "us-east-1", "GET", "/", emptyList(), listOf("host" to "h"), "UNSIGNED-PAYLOAD", "20250101T000000Z") },
            "RustSigner.presign" to { RustSigner.presign("id", "key", "us-east-1", "h", "/a", "20250101T000000Z", 60) },
            "RustShare.seal" to { RustShare.seal(shares, id, byteArrayOf(4)) },
            "RustShare.open" to { RustShare.open(shares, id, box) },
            "RustShare.sharesKey" to { RustShare.sharesKey(master) },
            "keys" to { RustFormat.keys(master) },
            "Keys.tag" to { keys.tag(id, 1, 1) },
            "sealer" to { RustFormat.sealer(master, 2, id, null, null) },
            "sealObject" to { RustFormat.sealObject(master, 2, id, byteArrayOf(1), null) },
            "openObject" to { RustFormat.openObject(master, 2, id, sealed) },
            "sealKeyObject" to { RustFormat.sealKeyObject(code, master) },
            "openKeyObject" to { RustFormat.openKeyObject(code, keyObject) },
            "repoCheck" to { RustFormat.repoCheck(code) },
            "RustReaders.parseLine" to { RustReaders.parseLine("{}") },
            "RustReaders.parseSegment" to { RustReaders.parseSegment("{\"seg\":1,\"seq\":1}".toByteArray()) },
            "RustReaders.parseHeader" to { RustReaders.parseHeader(sealed.copyOf(24), 2) },
            "RustReaders.contentRangeIs" to { RustReaders.contentRangeIs("bytes 0-1/2", 0, 1, 2) },
            "RustReaders.contentRangeStarts" to { RustReaders.contentRangeStarts("bytes 0-1/2", 2, null) },
            "RustReaders.isObjectUrl" to { RustReaders.isObjectUrl("https://h.example/o/x", "o/x") },
        )
    }

    @Test
    fun anErrorInTheFirstCallIsUnavailableFromEveryDoorAndTheLibraryIsTriedNoMore() {
        for (cause in listOf(NoClassDefFoundError("com/sun/jna/Structure"), UnsatisfiedLinkError("gcb_ffi"))) {
            val doors = everyDoor()
            RustFormat.failingWith(cause) {
                assertFalse(RustFormat.usable())
                assertEquals(cause.javaClass.simpleName, RustFormat.unusable())
                for ((what, door) in doors) unavailable(what, cause.javaClass.simpleName, door)
            }
        }
        assertNull("the real gate is back", RustFormat.unusable())
    }

    @Test
    fun theLogSaysWhichKindOfFailureItWasAndNothingElse() {
        for ((cause, kind) in listOf(
            NoClassDefFoundError("com/sun/jna/Structure") to "NoClassDefFoundError",
            UnsatisfiedLinkError("gcb_ffi") to "UnsatisfiedLinkError",
            ExceptionInInitializerError("UniffiLib") to "ExceptionInInitializerError",
            InternalException("panic") to "panic",
            IllegalStateException("another id") to "self-test mismatch",
            OutOfMemoryError() to "other",
        )) {
            RustFormat.failingWith(cause) { assertEquals(kind, RustFormat.unusable()) }
        }
        // A library that answers otherwise, through the real self-test.
        val wrong = RustFormat.SelfTestSample.COMMITTED.let { RustFormat.SelfTestSample(it.code, it.check.reversed(), it.wrapped, it.source, it.size, it.modifiedMs, it.id) }
        val e = runCatching { Gate { RustFormat.selfTest(wrong) }.pass() }.exceptionOrNull()
        assertEquals("self-test mismatch", RustFormat.kindOf(e as FormatUnavailable))
    }

    @Test
    fun aGateKeepsAnErrorAsUnavailable() {
        val cause = NoClassDefFoundError("com/sun/jna/Native")
        val gate = Gate { throw cause }
        repeat(2) {
            try {
                gate.pass()
                fail("passed")
            } catch (e: FormatUnavailable) {
                assertSame(cause, e.cause)
            }
        }
    }

    @Test
    fun aPanicOrALinkErrorAfterTheGateIsUnavailableNeverARefusal() {
        for (thrown in listOf(InternalException("panic"), UnsatisfiedLinkError("uniffi_gcb_ffi_fn"), NoClassDefFoundError("com/sun/jna/Pointer"))) {
            try {
                RustFormat.mapped { throw thrown }
                fail("answered")
            } catch (e: FormatUnavailable) {
                assertSame(thrown, e.cause)
            }
        }
    }
}

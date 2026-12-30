package com.markfoundry.gallery.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.InternalException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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

    private fun unavailable(what: String, block: () -> Any?) {
        try {
            block()
            fail("$what was answered")
        } catch (e: FormatUnavailable) {
            assertTrue(what, e.cause is LinkageError)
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
        )
    }

    @Test
    fun anErrorInTheFirstCallIsUnavailableFromEveryDoorAndTheLibraryIsTriedNoMore() {
        for (cause in listOf(NoClassDefFoundError("com/sun/jna/Structure"), UnsatisfiedLinkError("gcb_ffi"))) {
            val doors = everyDoor()
            RustFormat.failingWith(cause) {
                assertFalse(RustFormat.usable())
                assertEquals(cause.javaClass.simpleName, RustFormat.unusable())
                for ((what, door) in doors) unavailable(what, door)
            }
        }
        assertNull("the real gate is back", RustFormat.unusable())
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

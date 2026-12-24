package com.markfoundry.gallery.ml

import org.junit.Assert.fail
import org.junit.Test

/**
 * What of [OrtTensorRunner] runs on the JVM: only how it fails. The onnxruntime-android AAR ships native libraries for
 * Android alone, so here (as on a phone whose ABI is missing) the runtime cannot load. Loading a real model, the
 * shapes it reports and inference can only be checked on a device (docs/models.md, section 9).
 */
class OrtTensorRunnerTest {
    @Test
    fun aRuntimeThatCannotLoadIsAModelErrorEveryTimeNotACrash() {
        // The first call fails with UnsatisfiedLinkError, every later one with NoClassDefFoundError (the class's
        // static setup failed once). "Try again" makes that second call, so both must come back as a ModelLoadException.
        repeat(3) { i ->
            try {
                OrtTensorRunner.create(ByteArray(64) { 7 }).close()
                fail("call $i: the runtime cannot load on the JVM")
            } catch (_: ModelLoadException) {
            }
        }
    }
}

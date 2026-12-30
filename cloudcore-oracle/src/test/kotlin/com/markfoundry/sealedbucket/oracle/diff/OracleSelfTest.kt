package com.markfoundry.sealedbucket.oracle.diff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The harness run with the oracle as its own subject: no difference, and every tamper of the catalogue is refused by the oracle itself. */
class OracleSelfTest {
    @Test
    fun theOracleAgreesWithItselfOnEveryFunctionAndRefusesEveryTamper() {
        val report = Differential(Oracle, listOf(1L), perKind = 8, perFunction = 150, tamperEvery = 4).run()
        println(report.summary())
        assertEquals(report.summary(), 0, report.differences.size)
        for (f in listOf("seal", "open what the oracle sealed", "oracle opens what the subject sealed", "tamper", "tamper (oracle)", "metadata block",
            "oracle ranged read of the subject's original", "range plan", "chunk", "id", "tag", "stamp", "object key", "repo check", "key object", "code parse", "code format", "sign", "presign")) {
            assertTrue("$f ran", (report.cases[f] ?: 0) > 0)
        }
        assertTrue("the catalogue is big enough", report.cases.getValue("tamper") > 1000)
    }

    @Test
    fun aSeedNamesTheSameCases() {
        val a = Gen(42).sealCase(1, false)
        val b = Gen(42).sealCase(1, false)
        assertEquals(hex(a.plain), hex(b.plain))
        assertEquals(hex(a.meta!!), hex(b.meta!!))
        assertEquals(Gen(7).typedCode("A", "B") + Gen(7).signCase(0).path, Gen(7).typedCode("A", "B") + Gen(7).signCase(0).path)
    }
}

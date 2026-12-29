package com.markfoundry.gallery.oracle.diff

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The bindings against the oracle (compiled in only with -Poracle.bindings until :cloudcore-rust carries R1's surface; then it joins
 * RustVsOracleTest). Seeds and cases as RustVsOracleTest. Known classes ([Known]) are counted and printed, not failed: they wait for a decision.
 */
class RustBindingsVsOracleTest {
    private val seeds: List<Long> = System.getProperty("oracle.seeds")?.split(",")?.map { it.trim().toLong() } ?: listOf(1L, System.currentTimeMillis())
    private val cases = System.getProperty("oracle.cases")?.toInt() ?: 2000

    @Test
    fun theBindingsAgreeWithTheOracle() {
        val report = Differential(Bindings(), seeds, perKind = cases / 10, perFunction = cases).run()
        println(report.summary())
        assertEquals(report.summary(), 0, report.differences.size)
    }
}

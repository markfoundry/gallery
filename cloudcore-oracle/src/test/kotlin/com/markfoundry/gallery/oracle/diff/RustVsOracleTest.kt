package com.markfoundry.gallery.oracle.diff

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The Rust format layer against the oracle, byte for byte (docs: tmp/rust-wiring-plan.md section 1.3). Seeds: -Poracle.seeds (comma list),
 * else three fixed ones and one from the clock, all printed so a red run can be repeated. -Poracle.cases sets the cases a function.
 */
class RustVsOracleTest {
    private val seeds: List<Long> = System.getProperty("oracle.seeds")?.split(",")?.map { it.trim().toLong() } ?: listOf(1L, 2L, 3L, System.currentTimeMillis())
    private val cases = System.getProperty("oracle.cases")?.toInt() ?: 2000
    private val work = File(System.getProperty("oracle.work") ?: "build/oracle-work")

    private fun agree(subject: Subject, perKind: Int) {
        val report = Differential(subject, seeds, perKind = perKind, perFunction = cases).run()
        println(report.summary())
        assertEquals(report.summary(), 0, report.differences.size)
    }

    /** The gcb interop host (rust/host): until the bindings are on the test path, the core's differences show up here. */
    @Test
    fun theGcbHostAgreesWithTheOracle() {
        val gcb = System.getProperty("oracle.gcb")
        assumeTrue("no -Poracle.gcb: build it with cloudcore-oracle/build-host.sh", gcb != null)
        val host = File(gcb!!)
        check(host.canExecute()) { "no gcb binary at the given path" }
        try {
            agree(GcbHost(host, File(work, "gcb")), perKind = cases / 40)
        } finally {
            File(work, "gcb").deleteRecursively()
        }
    }
}

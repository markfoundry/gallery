package com.markfoundry.sealedbucket.oracle.diff

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The Rust format layer against the oracle, byte for byte (docs: tmp/rust-wiring-plan.md section 1.3). Seeds: -Poracle.seeds (comma list),
 * else seed 1 and one from the clock, all printed so a red run can be repeated. -Poracle.cases sets the cases a function.
 */
class RustVsOracleTest {
    private val seeds: List<Long> = System.getProperty("oracle.seeds")?.split(",")?.map { it.trim().toLong() } ?: listOf(1L, System.currentTimeMillis())
    private val cases = System.getProperty("oracle.cases")?.toInt() ?: 2000
    private val work = File(System.getProperty("oracle.work") ?: "build/oracle-work")

    private fun agree(subject: Subject, perKind: Int): Report {
        val report = Differential(subject, seeds, perKind = perKind, perFunction = cases).run()
        println(report.summary())
        assertEquals(report.summary(), 0, report.differences.size)
        return report
    }

    /**
     * The package's own classes (:cloudcore): today the JCA code, so this proves the harness against a second copy; after the swap the Kotlin
     * wrappers over Rust, the bridge itself.
     */
    @Test
    fun thePackageAgreesWithTheOracle() {
        val report = agree(Package, perKind = cases / 50)
        // The signer's wrapper lower-cases header names in Kotlin before they cross, so S2 is answered as Kotlin did (as are C2 and C3, which the
        // runner counts as differences for any subject but the raw bindings); S1 is left only for U+0085, as values are trimmed in Kotlin too.
        assertEquals(report.summary(), emptyList<String>(), report.known.keys.map { it.substringBefore(' ') }.filter { it == "S2" })
    }

    /** The Rust library through the UniFFI bindings, as the wrappers will call it: the surface of plan section 1.2. */
    @Test
    fun theBindingsAgreeWithTheOracle() {
        agree(Bindings(), perKind = cases / 20)
    }

    /** The gcb interop host (rust/host, its own JSON protocol): it seals with a given salt, so objects are compared before any re-seal. */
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

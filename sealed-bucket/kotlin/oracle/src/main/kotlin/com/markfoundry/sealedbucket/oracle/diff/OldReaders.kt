package com.markfoundry.sealedbucket.oracle.diff

import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudEntry
import org.json.JSONObject

/**
 * The JSONObject step of the Kotlin index reader the Rust core replaced in stage 1b, as the oracle's copy has it: the type checks it ran on a
 * parsed object (an `Int` or a `Long` is a whole number, a `Double`, `BigDecimal` or `BigInteger` is not). The package reads text in Rust now, so
 * these checks are no longer the package's; the tests that held them hold this copy, and their text twins hold the package.
 */
object OldReaders {
    /** `E` (an entry), `N` (a newer format's line) or `D` (damage) for the object [o], as CloudEntry.entryOf read it. */
    fun entryOf(o: JSONObject): String = when (CloudEntry.entryOf(o)) {
        is CloudEntry.Companion.Line.Entry -> "E"
        CloudEntry.Companion.Line.Newer -> "N"
        CloudEntry.Companion.Line.Malformed -> "D"
    }

    /** A segment's number and the numbers it replaces from its parsed first line, or null, as CloudEntry.header read it. */
    fun segmentHeader(head: JSONObject): Pair<Int, List<Int>>? = CloudEntry.header(head)
}

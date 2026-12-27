package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import java.io.IOException

/**
 * A photo's original bytes read whole between two reads of its row (design 1.3): the size, DATE_MODIFIED, GENERATION_MODIFIED and
 * the Trash flag must be the same before and after, and the bytes read must be the size the row gives. If not, the file was being
 * written while it was read: the hash is thrown away and the read done again, up to [TRIES] times. A permission taken back
 * ([LocationAccessLost]) is thrown, never turned into a redacted read.
 */
object BracketedRead {
    const val TRIES = 3

    fun read(port: LocalPort, ref: LocalRef, trashed: Boolean = false): LocalRead {
        if (!port.canReadOriginals) throw LocationAccessLost()
        repeat(TRIES) {
            val before = rowOf(port, ref) ?: return LocalRead.NotRead
            val row = before.row ?: return LocalRead.Gone
            if (row.trashed != trashed) return LocalRead.Gone
            val print = try {
                port.openOriginal(ref, trashed).use(Fingerprint::of)
            } catch (e: LocationAccessLost) {
                throw e
            } catch (e: IOException) {
                return LocalRead.NotRead
            } catch (e: RuntimeException) {
                // A SecurityException, or a provider that fails oddly: not read, so not verified.
                return LocalRead.NotRead
            }
            val after = rowOf(port, ref) ?: return LocalRead.NotRead
            if (after.row == row && print.size == row.sizeBytes) return LocalRead.Read(row, print)
        }
        return LocalRead.Changing
    }

    /** The row, wrapped so "no row" (gone) and "no answer" (null here) stay apart. */
    private class Looked(val row: LocalRow?)

    private fun rowOf(port: LocalPort, ref: LocalRef): Looked? = try {
        Looked(port.row(ref))
    } catch (e: IOException) {
        null
    }
}

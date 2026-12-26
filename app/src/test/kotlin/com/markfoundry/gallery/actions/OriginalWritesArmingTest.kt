package com.markfoundry.gallery.actions

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [OriginalWrites] needs a Context and WorkManager, so its arming of the hour timer and the job cannot run here. This reads its source: every
 * entry point that can leave an original in the backups folder calls `sweepLater()` whatever the outcome (a failed replace, a turn and a date
 * write leave one too), and none arms only after an undoable outcome.
 */
class OriginalWritesArmingTest {
    private val code = SourceScan.code(SourceScan.files().single { it.first == "actions/OriginalWrites.kt" }.second)

    /** The text of the member that starts with `fun [<T> ]name(`, up to the next member at the same indent. */
    private fun member(name: String): String {
        val start = Regex("""\n    (?:private )?(?:suspend )?fun (?:<T> )?$name\(""").find(code)?.range?.first ?: error("no entry point $name in OriginalWrites")
        val next = Regex("""\n    (?:suspend |private |internal |fun |val |var |companion |@)""").find(code, start + 5)?.range?.first ?: code.length
        return code.substring(start, next)
    }

    @Test
    fun everyEntryPointThatCanLeaveAnOriginalArmsTheTimerWhateverTheOutcome() {
        for (name in listOf("replace", "undoReplace", "undoPlan", "backupFor", "writeInPlace", "removeLocation", "writeDates", "undoDates", "recoverOnce", "sweepExpired")) {
            assertTrue("$name must call sweepLater()", member(name).contains("sweepLater()"))
        }
    }

    @Test
    fun noEntryPointArmsOnlyAfterAnOutcomeThatKeepsAnOriginal() {
        val conditional = Regex("""if \([^\n]*\)[ \t]*sweepLater\(\)""").findAll(code).map { it.value }.toList()
        assertEquals("sweepLater() is called unconditionally", emptyList<String>(), conditional)
    }

    @Test
    fun removeLocationWritesOnlyBytesCutFromThePhotoAsItStillIs() {
        val text = member("removeLocationLocked")
        assertTrue("the bytes it cuts from are fingerprinted when read", text.contains("val basedOn = Fingerprint.of(temp)"))
        assertTrue("and the replace refuses when the photo holds anything else by then", text.contains("basedOn = basedOn"))
    }
}

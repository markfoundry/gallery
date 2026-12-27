package com.markfoundry.gallery.actions

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every write of [OriginalWrites] that can leave an original in the backups folder arms the hour timer and its job ([OriginalWrites] `sweepLater`),
 * whatever the outcome (a failed replace, a turn and a date write leave one too). The real entry points run here, on the real engines, with a
 * context that has no folders of the phone and no right to read locations: each write ends in a refusal or a no-op, which is the outcome that
 * matters (arming must not wait for a write that kept something), and the test counts the calls of the injected `arm`.
 */
class OriginalWritesArmingTest {
    private val dir = Files.createTempDirectory("arming").toFile()
    private val armed = AtomicInteger()
    private val item: MediaItem = testItem(7)

    /** A context with only the folders [OriginalWrites] and the date store read; the location permission is denied. */
    private class FakeContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = dir
        override fun getCacheDir(): File = dir
        override fun getFilesDir(): File = FILES
        override fun checkSelfPermission(permission: String): Int = PackageManager.PERMISSION_DENIED
    }

    private class Gate : WriteGate {
        override val canManage = false
        override suspend fun ask(items: List<MediaItem>): Boolean? = null
        override fun changed() {}
    }

    private fun writes() = OriginalWrites(FakeContext(dir), Gate(), arm = { armed.incrementAndGet() }, main = Dispatchers.Unconfined, recoveredFlag = AtomicBoolean(false))

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** Runs [call] on a fresh [OriginalWrites] and says how many times it armed. */
    private fun armsOf(call: suspend (OriginalWrites) -> Any?): Pair<Any?, Int> = runBlocking {
        armed.set(0)
        val result = call(writes())
        result to armed.get()
    }

    private val file = File(dir, "edit.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private val driven: Map<String, suspend (OriginalWrites) -> Any?> = linkedMapOf(
        "replace" to { w -> w.replace(item, file) },
        "undoReplace" to { w -> w.undoReplace(item) },
        "undoPlan" to { w -> w.undoPlan(item) },
        "backupFor" to { w -> w.backupFor(item) },
        "writeInPlace" to { w -> w.writeInPlace(item, refused = { "refused" }) { "written" } },
        "removeLocation" to { w -> w.removeLocation(item, DateSaveMode.WRITE_FILE) },
        "writeDates" to { w -> w.writeDates(emptyList(), DateSaveMode.WRITE_FILE, ZoneOffset.UTC, { false }) { } },
        // The write it undoes arms once itself: the count starts again after it, so only the undo's own arm is counted.
        "undoDates" to { w ->
            val written = w.writeDates(emptyList(), DateSaveMode.WRITE_FILE, ZoneOffset.UTC, { false }) { }
            armed.set(0)
            w.undoDates(written, ZoneOffset.UTC)
        },
        "recoverOnce" to { w -> w.recoverOnce() },
        "sweepExpired" to { w -> w.sweepExpired() },
    )

    /** What the class has as public members and is not a write of an original: reads, and the copies the app made itself. */
    private val notWrites = setOf("canUndo", "holdsOriginal", "trashCopies")

    @Test
    fun everyWriteThatCanLeaveAnOriginalArmsTheTimerWhateverTheOutcome() {
        for ((name, call) in driven) {
            val (result, count) = armsOf(call)
            assertEquals("$name must arm the hour timer, once ($result)", 1, count)
        }
    }

    @Test
    fun theWritesAreDrivenToARefusalNotToAnOutcomeThatKeptSomething() {
        // The point of "whatever the outcome": none of these kept an original, and each still armed.
        for (name in listOf("replace", "undoReplace", "removeLocation")) {
            val (result, count) = armsOf(driven.getValue(name))
            assertFalse("$name: $result", result is ReplaceOutcome.Replaced || (result is LocationOutcome.Removed))
            assertEquals("$name armed after a refusal", 1, count)
        }
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.LOCATION_HIDDEN), armsOf(driven.getValue("replace")).first)
        assertEquals(UndoPlan.UNKNOWN, armsOf(driven.getValue("undoPlan")).first)
        assertEquals(BackupPlan.UNKNOWN, armsOf(driven.getValue("backupFor")).first)
    }

    @Test
    fun aNewPublicEntryPointMustBeDrivenAboveOrNamedAsNotAWrite() {
        // Reflection, not a list in a test that nobody updates: a public member this file neither drives nor names fails here.
        val members = OriginalWrites::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && !it.name.startsWith("get") }
            .map { it.name }.toSet()
        val known = driven.keys + notWrites
        assertEquals("members this test does not know: ${members - known}; members it names that are gone: ${known - members}", known, members)
    }

    // The source of one member still matters for one guarantee that has no seam: what removeLocation cuts its bytes from.
    private val code = SourceScan.code(SourceScan.files().single { it.first == "actions/OriginalWrites.kt" }.second)

    /** The text of the member that starts with `fun [<T> ]name(`, up to the next member at the same indent. */
    private fun member(name: String): String {
        val start = Regex("""\n    (?:private )?(?:suspend )?fun (?:<T> )?$name\(""").find(code)?.range?.first ?: error("no entry point $name in OriginalWrites")
        val next = Regex("""\n    (?:suspend |private |internal |fun |val |var |companion |@)""").find(code, start + 5)?.range?.first ?: code.length
        return code.substring(start, next)
    }

    @Test
    fun removeLocationWritesOnlyBytesCutFromThePhotoAsItStillIs() {
        val text = member("removeLocationLocked")
        assertTrue("the bytes it cuts from are fingerprinted when read", text.contains("val basedOn = Fingerprint.of(temp)"))
        assertTrue("and the replace refuses when the photo holds anything else by then", text.contains("basedOn = basedOn"))
    }

    private companion object {
        /** The date store is one per process and keeps the folder it first saw. */
        val FILES: File = Files.createTempDirectory("arming-files").toFile().also { it.deleteOnExit() }
    }
}

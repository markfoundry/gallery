package com.markfoundry.gallery.backup

import android.database.sqlite.SQLiteException
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.withoutTheEngine
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSkip
import com.markfoundry.sealedbucket.domain.BackupSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The look the app takes at the drive when it opens, run through its real code with the phone replaced by a fake. */
class BackupAutoLookTest {
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3A"
    private val now = 1_800_000_000_000L
    private val camera = (1L..3L).map { testItem(it, sizeBytes = 1_000).copy(relativePath = "DCIM/Camera/", bucket = "Camera") }

    private class Env(var config: BackupConfig, val ledger: BackupLedger = MemoryLedger()) : AutoEnv {
        var reachable = true
        var canWrite = true
        var allowed = true
        var held = false
        var running = false
        var free: Long? = null
        var started = 0
        val startedFor = ArrayList<String>()
        var takesFiles = true
        var takesFilesAsked = 0
        var ledgerCalls = 0
        var sourcesFor = 0

        override fun config() = config
        override fun reachable(tree: String) = reachable
        override fun canWrite(tree: String) = canWrite
        override fun libraryAllowed() = allowed
        override fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>? {
            sourcesFor++
            return if (held) null else BackupSelection.sources(items, config.albums)
        }
        override fun ledger(): BackupLedger {
            ledgerCalls++
            return ledger
        }
        override fun running() = running
        override fun freeBytes(tree: String) = free
        override fun takesNewFiles(tree: String): Boolean {
            takesFilesAsked++
            return takesFiles
        }
        override fun startAuto(forTarget: String) {
            started++
            startedFor += forTarget
        }
    }

    private fun on(autoOn: Boolean = true) = BackupConfig(treeUri = tree, destName = "Card", autoOnOpen = autoOn)

    private fun look(env: Env, items: List<MediaItem>? = camera, at: Long = now, wait: Long = 50) =
        runBlocking { BackupAutoLook(env, wait).look(at, MutableStateFlow(items)) }

    @Test
    fun withAutoOffNothingIsReadAndNothingStarts() {
        val env = Env(on(autoOn = false))
        assertFalse(look(env))
        assertEquals(0, env.ledgerCalls)
        assertEquals(0, env.started)
    }

    @Test
    fun aReachableDriveWithNewPhotosStartsARunFromTheListTheScreenAlreadyHas() {
        val env = Env(on())
        assertTrue(look(env))
        assertEquals(1, env.started)
        assertEquals("the screen's list was used, not a second read of the library", 1, env.sourcesFor)
        assertEquals("the start is bound to the drive that was looked at: if a bucket is chosen before it comes to run, it does nothing", listOf(BackupTargetIds.saf(tree)), env.startedFor)
    }

    @Test
    fun aDriveThatIsNotThereOrNotWritableOrNoPhotoAccessStartsNothing() {
        for (change in listOf<(Env) -> Unit>({ it.reachable = false }, { it.canWrite = false }, { it.allowed = false })) {
            val env = Env(on()).also(change)
            assertFalse(look(env))
            assertEquals(0, env.started)
        }
    }

    @Test
    fun aRunAlreadyGoingOrAVaultImportOpenStartsNothing() {
        assertFalse(look(Env(on()).also { it.running = true }))
        assertFalse(look(Env(on()).also { it.held = true }))
    }

    @Test
    fun aLibraryThatIsNotReadYetGivesUpAndTheNextOpeningLooksAgain() {
        val env = Env(on())
        val lookAt = BackupAutoLook(env, 30)
        assertFalse(runBlocking { lookAt.look(now, MutableStateFlow<List<MediaItem>?>(null)) })
        // Not a quarter of an hour of waiting: the very next opening, with the list now there, starts the run.
        assertTrue(runBlocking { lookAt.look(now + 1_000, MutableStateFlow(camera)) })
    }

    @Test
    fun aSecondLookWithinTheGapDoesNothing() {
        val env = Env(on())
        val lookAt = BackupAutoLook(env, 50)
        assertTrue(runBlocking { lookAt.look(now, MutableStateFlow(camera)) })
        assertFalse(runBlocking { lookAt.look(now + 60_000, MutableStateFlow(camera)) })
        assertEquals(1, env.started)
    }

    @Test
    fun aLedgerThatCannotBeReadIsNoLookAndNeverACrash() {
        val broken = object : BackupLedger by MemoryLedger() {
            override fun records(target: String): Map<String, BackupRecord> = throw LedgerFull()
        }
        val env = Env(on(), broken)
        assertFalse(look(env))
        assertEquals(0, env.started)
        val sqlite = object : BackupLedger by MemoryLedger() {
            override fun skipped(target: String): Map<String, BackupSkip> = throw SQLiteException("database disk image is malformed")
        }
        assertFalse(look(Env(on(), sqlite)))
        val finish = object : BackupLedger by MemoryLedger() {
            override fun lastFinish(target: String): BackupFinish? = throw LedgerFull()
        }
        assertFalse(look(Env(on(), finish)))
    }

    @Test
    fun aFullDriveThatHidesItsRoomIsTriedAgainADayLater() {
        val ledger = MemoryLedger()
        val id = BackupTargetIds.saf(tree)
        ledger.setFinish(id, BackupFinish(BackupResult(BackupEnd.DriveFull, 5, 0, 0, 100, 3), now - 1_000, freeAtEnd = null, target = id))
        val env = Env(on(), ledger)
        assertFalse(look(env, at = now))
        assertTrue(look(Env(on(), ledger), at = now + BackupAutoRule.RETRY_UNKNOWN_ROOM_MS))
    }

    @Test
    fun aGrantThatCameBackIsNotWaitedFor() {
        val ledger = MemoryLedger()
        val id = BackupTargetIds.saf(tree)
        ledger.setFinish(id, BackupFinish(BackupResult(BackupEnd.NoAccess, 0, 0, 0, 0, 0), now - 1_000, target = id))
        assertTrue(look(Env(on(), ledger)))
    }

    @Test
    fun aWriteProtectedCardThatTakesFilesAgainStartsTheNextRun() {
        val ledger = MemoryLedger()
        val id = BackupTargetIds.saf(tree)
        ledger.setFinish(id, BackupFinish(BackupResult(BackupEnd.ReadOnly, 0, 0, 0, 0, 3), now - 60_000, target = id))
        val stillLocked = Env(on(), ledger).also { it.takesFiles = false }
        assertFalse(look(stillLocked))
        assertEquals("the root was asked", 1, stillLocked.takesFilesAsked)
        val unlocked = Env(on(), ledger)
        assertTrue(look(unlocked))
        assertEquals(1, unlocked.started)
    }

    @Test
    fun theRootIsAskedWhetherItTakesFilesOnlyAfterAReadOnlyEnding() {
        val env = Env(on())
        assertTrue(look(env))
        assertEquals(0, env.takesFilesAsked)
    }

    @Test
    fun withAnEngineThatCannotBeUsedNothingIsKnownSoNothingStarts() {
        val env = Env(on())
        assertFalse(withoutTheEngine { look(env) })
        assertEquals(0, env.started)
    }
}

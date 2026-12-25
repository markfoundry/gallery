package com.markfoundry.gallery.backup

import android.database.sqlite.SQLiteException
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.BackupSkip
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.testItem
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
        override fun startAuto() {
            started++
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

    // The open-time look is called from one place and reads no library of its own.
    private fun source(path: String) = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == path }.second)

    @Test
    fun theAppHandsTheLookItsOwnLibraryListAndTheLookReadsNoOther() {
        val calls = com.markfoundry.gallery.SourceScan.calls(source("ui/AppRoot.kt"), "BackupAuto.onAppOpened")
        assertEquals("the app root is the one caller", 1, calls.size)
        assertEquals(listOf("context", "vm.items"), calls.single().second)
        val look = source("backup/BackupAutoLook.kt")
        assertFalse("no second read of the library", look.contains("MediaSource.read"))
        assertTrue("the real entry point runs the look that is tested here", look.contains("taking.look(nowMs, library)"))
    }
}

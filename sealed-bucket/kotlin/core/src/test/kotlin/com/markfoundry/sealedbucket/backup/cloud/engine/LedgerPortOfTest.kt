package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupFinishCodec
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.ffi.HostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.markfoundry.sealedbucket.ffi.BackupRecord as EngineRecord
import com.markfoundry.sealedbucket.ffi.BackupRun as EngineRun
import com.markfoundry.sealedbucket.ffi.BackupSkip as EngineSkip

/** The phone's ledger as the engine's port: what the engine writes is what the app reads, and a failure never reads as an empty ledger. */
class LedgerPortOfTest {
    private val target = "cloud:s3.example.com/photos/phone/"
    private val warnings = mutableListOf<String>()
    private val log = object : CoreLog {
        override fun d(tag: String, message: String) = Unit

        override fun i(tag: String, message: String) = Unit

        override fun w(tag: String, message: String) {
            warnings += message
        }
    }

    @Test
    fun aRecordTheEngineWritesIsTheAppsRecordAndReadsBack() {
        val ledger = MemoryLedger()
        val port = LedgerPortOf(ledger, log)
        port.record(target, EngineRecord("DCIM/Camera/a.jpg", 1_234, 5_678, "o/abc", 9_999))
        assertEquals(mapOf("DCIM/Camera/a.jpg" to BackupRecord("DCIM/Camera/a.jpg", 1_234, 5_678, "o/abc", 9_999)), ledger.records(target))
        assertEquals(listOf(EngineRecord("DCIM/Camera/a.jpg", 1_234, 5_678, "o/abc", 9_999)), port.records(target))
        port.forget(target, "DCIM/Camera/a.jpg")
        assertTrue(port.records(target).isEmpty())
    }

    @Test
    fun aFullLedgerIsFullAndAnyOtherRefusalFailed() {
        val ledger = MemoryLedger().apply { fullAfterRecords = 0 }
        val port = LedgerPortOf(ledger, log)
        assertTrue(runCatching { port.record(target, EngineRecord("a", 1, 1, "o/a", 1)) }.exceptionOrNull() is HostException.Full)
        val refusing = object : com.markfoundry.sealedbucket.backup.BackupLedger by MemoryLedger() {
            override fun record(target: String, record: BackupRecord) = throw IllegalStateException("closed")
        }
        assertTrue(runCatching { LedgerPortOf(refusing, log).record(target, EngineRecord("a", 1, 1, "o/a", 1)) }.exceptionOrNull() is HostException.Failed)
    }

    @Test
    fun aLedgerThatCannotBeReadEndsTheCallInsteadOfReadingEmpty() {
        val unreadable = object : com.markfoundry.sealedbucket.backup.BackupLedger by MemoryLedger() {
            override fun records(target: String) = throw IllegalStateException("the database is locked")
        }
        val thrown = runCatching { LedgerPortOf(unreadable, log).records(target) }.exceptionOrNull()
        assertTrue("$thrown", thrown is PortFailed && thrown.message == "a host port failed" && thrown.stackTrace.isEmpty() && thrown.cause == null)
    }

    @Test
    fun runsAndSkipsCrossFieldForField() {
        val ledger = MemoryLedger()
        val port = LedgerPortOf(ledger, log)
        assertNull(port.lastRun(target))
        port.setLastRun(target, EngineRun(10, 2, 300, 1, false))
        assertEquals(EngineRun(10, 2, 300, 1, false), port.lastRun(target))
        port.skip(target, EngineSkip("b.mp4", 4, 5, "too large", 6))
        assertEquals(listOf(EngineSkip("b.mp4", 4, 5, "too large", 6)), port.skipped(target))
        port.clear(target)
        assertNull(port.lastRun(target))
        assertTrue(port.skipped(target).isEmpty())
    }

    @Test
    fun theRunsFinishCrossesAsTheAppsOwnBytes() {
        val ledger = MemoryLedger()
        val port = LedgerPortOf(ledger, log)
        val finish = BackupFinish(BackupResult(BackupEnd.Complete, 3, 1, 0, 4_096, 0), 77, 1_000)
        val bytes = BackupFinishCodec.encode(finish).toByteArray(Charsets.UTF_8)
        port.setFinish(target, bytes)
        assertEquals(finish.copy(target = target), ledger.lastFinish(target))
        assertEquals(String(bytes, Charsets.UTF_8), String(checkNotNull(port.lastFinish(target)), Charsets.UTF_8))
        port.setFinish(target, "not json".toByteArray())
        assertEquals("a finish that does not read leaves the last one", finish.copy(target = target), ledger.lastFinish(target))
        assertEquals(1, warnings.size)
    }

    @Test
    fun aWriteTheLedgerRefusesIsDroppedAndLoggedNeverThrown() {
        val refusing = object : com.markfoundry.sealedbucket.backup.BackupLedger by MemoryLedger() {
            override fun setLastRun(target: String, run: com.markfoundry.sealedbucket.domain.BackupRun) = throw IllegalStateException()

            override fun hasRoom(): Boolean = throw IllegalStateException()
        }
        val port = LedgerPortOf(refusing, log)
        port.setLastRun(target, EngineRun(1, 1, 1, 0, true))
        assertEquals(listOf("setLastRun: the ledger refused the write, IllegalStateException"), warnings)
        assertTrue("a ledger that cannot say has room", port.hasRoom())
        assertFalse(LedgerPortOf(MemoryLedger().apply { room = false }, log).hasRoom())
    }
}

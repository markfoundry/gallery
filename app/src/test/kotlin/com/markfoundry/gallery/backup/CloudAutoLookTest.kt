package com.markfoundry.gallery.backup

import com.markfoundry.gallery.backup.BackupAutoRule.CloudNo
import com.markfoundry.gallery.backup.BackupAutoRule.CloudPhone
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The look the automatic cloud backup takes (every six hours, and soon after new photos), run through its real code with the phone replaced by a fake. */
class CloudAutoLookTest {
    private val target = "cloud:host/bucket/"
    private val now = 1_800_000_000_000L
    private val camera = (1L..3L).map { testItem(it, sizeBytes = 1_000).copy(relativePath = "DCIM/Camera/", bucket = "Camera") }
    private val allowed = CloudConfig(host = "h", region = "r", bucket = "b", consentHost = "h", consentBucket = "b")

    private inner class Env(var cloud: CloudConfig = allowed, val ledger: BackupLedger = MemoryLedger()) : CloudAutoEnv {
        var config = BackupConfig(cloudTarget = target, destName = "b on h")
        var canRead = true
        var phone = CloudPhone(charging = true, unmetered = true, batterySaver = false, memoryShort = false)
        var items: List<MediaItem>? = camera
        var held = false
        var active = false
        var restoring = false
        var lastStart = 0L
        var libraryReads = 0
        val started = ArrayList<String>()

        override fun config() = config
        override fun cloud() = cloud
        override fun canRead() = canRead
        override fun phone() = phone
        override fun items(): List<MediaItem>? {
            libraryReads++
            return items
        }
        override fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>? = if (held) null else BackupSelection.sources(items, config.albums)
        override fun ledger() = ledger
        override fun active() = active
        override fun restoring() = restoring
        override fun lastStartMs() = lastStart
        override fun start(forTarget: String, nowMs: Long) {
            started += forTarget
            lastStart = nowMs
            active = true
        }
    }

    @Test
    fun newPhotosOnTheChargerAndWiFiStartOneAutomaticRunForTheBucket() {
        val env = Env()
        assertNull(CloudAutoLook(env).look(now))
        assertEquals(listOf(target), env.started)
    }

    @Test
    fun thePhonesStateIsAskedBeforeTheLibraryIsRead() {
        val env = Env().apply { phone = phone.copy(charging = false) }
        assertEquals(CloudNo.NOT_CHARGING, CloudAutoLook(env).look(now))
        assertEquals("nothing is read for a look that cannot start", 0, env.libraryReads)
        assertTrue(env.started.isEmpty())
        val off = Env(cloud = allowed.copy(autoBackup = false))
        assertEquals(CloudNo.OFF, CloudAutoLook(off).look(now))
        assertEquals(0, off.libraryReads)
    }

    @Test
    fun nothingNewStartsNothing() {
        val env = Env()
        for (s in BackupSelection.sources(camera, env.config.albums)) env.ledger.record(target, BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/x${s.key.hashCode()}", now))
        assertEquals(CloudNo.NOTHING_NEW, CloudAutoLook(env).look(now))
        assertTrue(env.started.isEmpty())
    }

    @Test
    fun aRunThatIsGoingOrWaitingIsNeverDoubled() {
        val env = Env().apply { active = true }
        assertEquals("a manual run, a retry or a job is there", CloudNo.ACTIVE, CloudAutoLook(env).look(now))
        assertTrue(env.started.isEmpty())
    }

    @Test
    fun manyLooksInARowStartOnce() {
        val env = Env()
        val look = CloudAutoLook(env)
        assertNull(look.look(now))
        // The run ended at once (say the bucket could not be reached) and photos keep arriving: every look inside the gap is refused.
        env.active = false
        for (i in 1..50) assertEquals(CloudNo.TOO_SOON, look.look(now + i * 10_000L))
        assertEquals(1, env.started.size)
        assertNull(look.look(now + BackupAutoRule.MIN_GAP_MS))
        assertEquals(2, env.started.size)
    }

    @Test
    fun aLibraryThatCannotBeReadOrAVaultHoldStartsNothing() {
        val unread = Env().apply { items = null }
        assertEquals(CloudNo.NO_PHOTO_ACCESS, CloudAutoLook(unread).look(now))
        val held = Env().apply { held = true }
        assertEquals(CloudNo.VAULT_HOLD, CloudAutoLook(held).look(now))
        val denied = Env().apply { canRead = false }
        assertEquals(CloudNo.NO_PHOTO_ACCESS, CloudAutoLook(denied).look(now))
        assertEquals(0, denied.libraryReads)
        val drive = Env().apply { config = BackupConfig(treeUri = "content://tree/1") }
        assertEquals("a drive is not this rule's", CloudNo.NOT_SET_UP, CloudAutoLook(drive).look(now))
    }
}

package com.markfoundry.gallery.convert

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The album Undos follow a HEIC conversion only if the albums store's remap records into the journal the album hub
 * reads (review 2, P3 3). The hub's tests record into a journal of their own, so this reads the wiring in the sources.
 */
class AlbumJournalWiringTest {
    private fun code(rel: String): String = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    @Test
    fun theAlbumsRemapIsRecordedInTheSharedJournalWithItsWrite() {
        val wiring = Regex("""store\("albums"\)\s*\{\s*ch\s*->\s*AlbumIdJournal\.shared\.recording\(ch\)\s*\{\s*OrganizeStores\.virtualAlbums\(app\)\.onChange\s*\{\s*AlbumRemap\.apply\(it,\s*ch\)""")
        assertTrue(wiring.containsMatchIn(code("convert/ConvertStores.kt")))
    }

    @Test
    fun theShellsHubReadsThatJournalAndHoldsTheProcesssBackupLock() {
        val hub = code("ui/albums/AlbumHub.kt")
        assertTrue("ids: AlbumIdJournal = AlbumIdJournal.shared," in hub)
        assertTrue("running: BackupRunning = BackupRunning.global," in hub)
        val shell = hub.substring(hub.indexOf("fun rememberAlbumHub("))
        assertFalse("the shell never hands the hub another journal", "ids =" in shell)
        assertFalse("or another lock", "running =" in shell)
        assertTrue("backupWork = { FreeUpScheduler.backupWorkRunning(app) }" in shell)
    }
}

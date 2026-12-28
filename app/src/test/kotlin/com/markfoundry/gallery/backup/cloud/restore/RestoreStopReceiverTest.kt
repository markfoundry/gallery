package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The restore notification's Stop is the card's Stop (counted, then the work is cancelled): only its own action reaches it (BackupStopReceiverTest reads the manifest). */
class RestoreStopReceiverTest {
    @Test
    fun onlyTheStopActionStops() {
        var stopped = 0
        assertTrue(RestoreStopReceiver.stopFor(RestoreStopReceiver.ACTION_STOP) { stopped++ })
        assertEquals(1, stopped)
        for (other in listOf(null, "", "com.markfoundry.gallery.backup.STOP", RestoreStopReceiver.ACTION_STOP.uppercase(), "android.intent.action.MAIN")) {
            assertFalse("[$other]", RestoreStopReceiver.stopFor(other) { stopped++ })
        }
        assertEquals(1, stopped)
    }

    @Test
    fun theReceiverCallsTheCountedStopThroughAnImmutableBroadcast() {
        val receiver = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/RestoreStopReceiver.kt" }.second)
        assertTrue(receiver.contains("stopFor(intent?.action) { RestoreScheduler.stop(context.applicationContext) }"))
        assertTrue(receiver.contains("PendingIntent.getBroadcast(") && receiver.contains("PendingIntent.FLAG_IMMUTABLE"))
        assertTrue("an explicit intent to this receiver", receiver.contains("Intent(context, RestoreStopReceiver::class.java)"))
    }
}

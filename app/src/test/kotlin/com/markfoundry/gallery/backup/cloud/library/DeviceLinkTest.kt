package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's network as the bucket's readers see it, read only through ui/models/DeviceConditions (NetworkOnlyInNetTest keeps it the one place). */
class DeviceLinkTest {
    @Test
    fun eachConnectionIsItsLink() {
        assertEquals(Link.UNMETERED, DeviceLink.of(Connection.WIFI))
        assertEquals("a metered network is mobile data, whatever its kind", Link.METERED, DeviceLink.of(Connection.MOBILE))
        assertEquals(Link.NONE, DeviceLink.of(Connection.NONE))
        assertEquals(Connection.entries.size, Connection.entries.map(DeviceLink::of).toSet().size)
    }

    @Test
    fun itIsReadFromDeviceConditionsWhenAskedAndTheRestoreUsesIt() {
        val link = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/library/DeviceLink.kt" }.second)
        assertTrue(link.contains("fun now(context: Context): Link = of(DeviceConditions.connection(context.applicationContext))"))
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/RestoreWorker.kt" }.second)
        assertTrue("the run's session and its stop read the network through it", worker.contains("RestoreWiring.open(app, scope) { DeviceLink.now(app) }") && worker.contains("{ DeviceLink.now(app) }, allowMetered)"))
    }
}

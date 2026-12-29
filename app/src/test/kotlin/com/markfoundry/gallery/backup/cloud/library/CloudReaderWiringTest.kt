package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.S3Client
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How the app's session wires the reader's tries (CloudSession.reader needs a Context, so CloudStores.kt is read). */
class CloudReaderWiringTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun stop() = rig.close()

    @Test
    fun theSessionAsksForTheInteractiveTriesAndThePhonesSessionPassesThemOn() {
        val asked = ArrayList<Int>()
        val keys = com.markfoundry.gallery.backup.cloud.CloudKeys(rig.master)
        CloudReader({ stop, tries -> asked += tries; rig.s3() }, keys, rig.code.copy(), "s", "t", { Link.UNMETERED }).use { it.newReads() }
        assertEquals(listOf(2, 2), asked)
        // CloudSession.reader needs a Context, so its wiring is read: the tries the reader asks for reach the client.
        val stores = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second)
        val reader = stores.substringAfter("fun reader(context: Context").substringBefore("\n    }\n")
        assertTrue(reader, reader.contains("client(config, { credentials }, consent, stop, maxTries = tries)"))
        assertTrue("and a client passes them to S3Client", stores.contains("config.prefix, stop, maxTries = maxTries, log = AppLog)"))
        assertTrue("the reader is closed with the screen's scope", reader.contains("reader.closeWith(job)"))
    }
}

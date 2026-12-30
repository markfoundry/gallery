package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry
import com.markfoundry.sealedbucket.backup.cloud.share.ShareKit
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRequest
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSigning
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTools
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What a visit writes to the host's log, now that it is the package's: the lines it wrote as the app's `BucketLibrary`, word for word and under the
 * same tag (`CloudLibrary`), and the link's own line from the [com.markfoundry.sealedbucket.backup.cloud.share.ShareCreator] it makes.
 */
class LibraryVisitLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val dir by lazy { tmp.newFolder() }
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()

    /** Each line as `tag: message`. */
    private val lines = CopyOnWriteArrayList<String>()
    private val log = object : CoreLog {
        override fun d(tag: String, message: String) {
            lines += "$tag: $message"
        }

        override fun i(tag: String, message: String) {
            lines += "$tag: $message"
        }

        override fun w(tag: String, message: String) {
            lines += "$tag: $message"
        }
    }

    @After
    fun stop() {
        for (s in scopes) s.cancel()
        rig.close()
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    private fun settled(library: LibraryVisit): LibraryState {
        val end = System.currentTimeMillis() + 15_000
        while (true) {
            val s = library.state.value
            if (s !is LibraryState.Idle && s !is LibraryState.Reading) return s
            if (System.currentTimeMillis() > end) fail("the visit did not settle")
            Thread.sleep(10)
        }
    }

    private fun awaitLine(line: String) {
        val end = System.currentTimeMillis() + 5_000
        while (line !in lines) {
            if (System.currentTimeMillis() > end) fail("no \"$line\" in $lines")
            Thread.sleep(10)
        }
    }

    @Test
    fun aVisitWritesItsLinesUnderItsOwnTag() {
        LibraryBucket.put(rig, LibraryKit.name(1), 1, (1..3).map { LibraryKit.entry(it) })
        val refused = LibraryVisit(VisitParts(rig, dir, refuse = CloudWhy.NOT_ALLOWED), log)
        refused.screenStarted()
        refused.read(scope(), allowMetered = false)
        settled(refused)
        awaitLine("CloudLibrary: session: cannot, why=NOT_ALLOWED")
        refused.end()
        val library = LibraryVisit(VisitParts(rig, dir, warmThrows = IllegalStateException("unforeseen")), log)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        assertTrue(settled(library) is LibraryState.Ready)
        awaitLine("CloudLibrary: visit: Done, rows 3")
        awaitLine("CloudLibrary: session: the first look at the phone failed, IllegalStateException")
        library.end()
    }

    @Test
    fun aLinkThatCannotBeListedIsSaidAndTheCreatorWritesToTheSameLog() {
        val items = listOf(ShareKit.put(rig, 1))
        LibraryBucket.put(rig, LibraryKit.name(1), 1, items.map { it.entry })
        val phone = VisitParts(rig, dir)
        // The phone's parts with the session's share tools, and a list of links that cannot be written.
        val parts = object : LibraryParts by phone {
            override fun open(scope: CoroutineScope): LibraryOpen {
                val r = (phone.open(scope) as LibraryOpen.Ready).reader
                val tools = ShareTools({ name, bytes -> rig.s3().put(name, bytes) }, ShareSigning(rig.server.credentials, rig.server.region, "127.0.0.1:${rig.server.port}", rig.server.bucket, rig.prefix))
                return LibraryOpen.Ready(r, tools)
            }

            override fun shareList(keys: CloudKeys, stamp: String): ShareList = throw IOException("no room")
        }
        val library = LibraryVisit(parts, log)
        library.screenStarted()
        library.read(scope(), allowMetered = false)
        settled(library)
        val entries = runBlocking { library.entries(items.map { it.entry.id }) }!!
        val made = library.make(ShareRequest(entries, ShareExpiry.Fixed.DAY_1, ShareTier.PRESIGNED, "https://viewer.example"), null, null, { _, _ -> }, { false })
        assertFalse("made, and not in the list", made.listed)
        assertTrue(lines.toString(), "CloudLibrary: make: the link could not be listed, IOException" in lines)
        assertEquals("the creator's own line, in the visit's log", 1, lines.count { it.endsWith("create: tier 1, 1 items") })
        library.end()
    }
}

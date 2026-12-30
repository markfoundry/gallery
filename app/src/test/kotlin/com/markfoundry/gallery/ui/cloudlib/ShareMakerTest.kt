@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.library.CloudOriginals
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryBucket
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryKit
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryOpen
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryParts
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbStore
import com.markfoundry.sealedbucket.backup.cloud.restore.LocalMatch
import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry
import com.markfoundry.sealedbucket.backup.cloud.share.ShareFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ShareKit
import com.markfoundry.sealedbucket.backup.cloud.share.ShareLink
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRequest
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSigning
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTools
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A link made over a real visit of the Cloud library (sealed-bucket/spec/WEB_SHARING.md section 7): the visit's session reads the headers, writes `s/<id>` through its
 * share tools and keeps the record in the list of links of that destination's stamp; a visit with no screen on makes nothing.
 */
class ShareMakerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder(), prefix = "phone/").also { it.writeRepo() } }
    private val dir by lazy { tmp.newFolder("phone") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun stop() {
        scope.cancel()
        rig.close()
    }

    private inner class Parts : LibraryParts {
        override fun open(scope: CoroutineScope): LibraryOpen {
            val r = rig.reader()
            r.closeWith(scope.coroutineContext.job)
            val tools = ShareTools({ name, bytes -> rig.s3().put(name, bytes) }, ShareSigning(rig.server.credentials, rig.server.region, "127.0.0.1:${rig.server.port}", rig.server.bucket, rig.prefix))
            return LibraryOpen.Ready(r, tools)
        }

        override fun index(reader: CloudReader) = LibraryIndex(reader, SegmentCache(File(dir, SegmentCache.ROOT), reader.stamp) { 1L shl 40 })
        override fun thumbs(reader: CloudReader, takenOf: (String) -> Long?) = ThumbStore(reader, File(dir, ThumbStore.DIR), freeBytes = { 1L shl 40 }, takenOf = takenOf)
        override fun originals(reader: CloudReader, sizeOf: (String) -> Long?) = CloudOriginals(reader, File(dir, "cloud-open"), sizeOf, { 1L shl 40 })
        override suspend fun match(reader: CloudReader): LocalMatch? = null
        override fun forgetSaved() {}
        override fun clearSavedCopies() {}
        override fun shareList(keys: CloudKeys, stamp: String) = ShareList(File(dir, ShareList.FILE), keys, stamp)
    }

    private fun settled(library: LibraryVisit): LibraryState {
        val end = System.currentTimeMillis() + 15_000
        while (true) {
            val s = library.state.value
            if (s !is LibraryState.Idle && s !is LibraryState.Reading) return s
            if (System.currentTimeMillis() > end) fail("the visit did not settle")
            Thread.sleep(10)
        }
    }

    @Test
    fun aLinkIsMadeOverTheVisitsSessionAndKeptInTheListOfItsDestination() {
        val items = listOf(ShareKit.put(rig, 1), ShareKit.put(rig, 2, thumb = false))
        LibraryBucket.put(rig, LibraryKit.name(1), 1, items.map { it.entry })
        val library = LibraryVisit(Parts())
        library.screenStarted()
        library.read(scope, allowMetered = false)
        assertTrue(settled(library) is LibraryState.Ready)
        val entries = runBlocking { library.entries(items.map { it.entry.id } + "f".repeat(64)) }!!
        assertEquals("an id the list does not name is left out", items.map { it.entry.id }, entries.map { it.id })
        val made = library.make(ShareRequest(entries, ShareExpiry.Fixed.DAY_1, ShareTier.PRESIGNED, "https://viewer.example"), null, null, { _, _ -> }, { false })
        assertTrue(made.listed)
        val link = ShareLink.parse(made.created.link.text)!!
        assertTrue("the manifest is in the bucket", rig.server.objects.containsKey(rig.prefix + link.id.objectName))
        // The list of that destination's stamp holds the whole link text, read back with the keys of the backup.
        val list = ShareList(File(dir, ShareList.FILE), rig.keys, rig.reader().stamp).all()
        assertEquals(listOf(made.created.link.text), list.map { it.link })
        assertEquals(2, list.single().photos)
        library.screenStopped()
        try {
            library.make(ShareRequest(entries, ShareExpiry.Fixed.DAY_1, ShareTier.PRESIGNED, "https://viewer.example"), null, null, { _, _ -> }, { false })
            fail("made with no screen on")
        } catch (e: ShareFailed) {
            assertEquals(OpenWhy.CLOSED, e.why)
        }
        library.end()
    }
}

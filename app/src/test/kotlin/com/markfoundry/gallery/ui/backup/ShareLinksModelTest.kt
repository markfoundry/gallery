@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.ui.backup

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareState
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import com.markfoundry.sealedbucket.net.FakeShareService
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.ShareGateway
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Share links (sealed-bucket/spec/WEB_SHARING.md section 7) over a real sealed list and the fake share service: a cancel is marked only once the service said 204,
 * Cancel all marks only this service's links, a tier 1 link or one of another host sends nothing, Remove takes it off the list, newest first.
 * The Kotlin share service here, the engine's in [ShareLinksModelRustTest].
 */
open class ShareLinksModelTest {
    @get:Rule val tmp = TemporaryFolder()
    protected val owner = FakeShareService.claim(5)
    /** The one `User-Agent` the service takes. */
    protected open val agent = FakeShareService.AGENT
    protected val service by lazy { FakeShareService(owner, agent) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val now = 1_767_004_200_000L
    private val keys = CloudKeys(ByteArray(32) { (it + 9).toByte() })
    private val stamp = keys.stamp("bucket-target")
    private val site = SiteFacts("https://viewer.example", "viewer.example", hasToken = true, serviceReady = true)
    private var seed = 1

    @After
    fun stop() {
        scope.cancel()
        service.close()
        keys.wipe()
    }

    private fun list() = ShareList(File(tmp.root, ShareList.FILE), keys, stamp)

    private fun record(tier: ShareTier, created: Long, end: Long = 0, host: String? = if (tier == ShareTier.SERVICE) "viewer.example" else null): ShareRecord {
        val id = ShareId.random { ByteArray(it) { (seed++).toByte() } }
        return ShareRecord(id, ByteArray(32) { 2 }, tier, created, end, 1, 0, "https://viewer.example/#${tier.number}.x.${id.hex}", host).also { list().add(it) }
    }

    private inner class Parts(var facts: SiteFacts? = site, var keysThere: Boolean = true) : LinksParts {
        var failEdit: Exception? = null
        var usable = true
        override fun usable(): Boolean = usable
        override fun load(): LinksNow? = if (!keysThere) null else list().let { LinksNow(it.all(), it.unreadable(), facts) }
        override fun <T> edit(block: (ShareList) -> T): T? {
            failEdit?.let { throw it }
            return if (!keysThere) null else block(list())
        }
        override fun registrar(): ServiceRegistrar = this@ShareLinksModelTest.registrar()
    }

    protected open fun registrar(): ServiceRegistrar =
        ServiceRegistrar(ShareGateway(LoopbackNet.sharePolicy("127.0.0.1", service.port), LoopbackNet.transport(), { true }, { owner }, FakeShareService.AGENT))

    private fun model(parts: Parts = Parts()) = ShareLinksModel(parts, scope, { now }, Dispatchers.Unconfined).also { it.reload() }

    private fun ready(m: ShareLinksModel) = m.state.value as LinksState.Ready

    private fun stateOf(id: ShareId) = list().all().first { it.id == id }.state(now)

    @Test
    fun theListIsNewestFirstAndNoKeysSaysSo() {
        val old = record(ShareTier.PRESIGNED, now - 5_000, now + 60_000)
        val new = record(ShareTier.SERVICE, now - 1_000)
        assertEquals(listOf(new.id, old.id), ready(model()).records.map { it.id })
        assertEquals(LinksState.NoKeys, model(Parts(keysThere = false)).state.value)
    }

    @Test
    fun aListThatCannotBeReadInThisProcessIsNeverALostKeyOrAnEmptyList() {
        // The library did not load: what the list holds is not known, and the key is not lost.
        assertEquals(LinksState.Unusable, model(Parts(keysThere = false).also { it.usable = false }).state.value)
        assertEquals("Share links cannot be used right now. Restart the app and try again.", ShareLinksText.UNUSABLE)
    }

    @Test
    fun cancelAsksTheServiceAndMarksTheLinkOnlyAfterItSaidSo() {
        val r = record(ShareTier.SERVICE, now - 1_000)
        val m = model()
        // The service fails: nothing is marked, and the page says why.
        service.fault = FakeShareService.Fault.Status(500, "{\"error\":\"server\"}")
        m.cancel(r.id)
        assertEquals(ShareState.LIVE, stateOf(r.id))
        assertEquals(ShareLinksText.cancelFailed(ServiceWhy.SERVICE_ERROR), ready(m).message)
        // It answers 204: marked cancelled, and the service revoked that very id.
        m.cancel(r.id)
        assertEquals(ShareState.CANCELLED, stateOf(r.id))
        assertTrue(r.id.hex in service.revoked)
        assertEquals(ShareLinksText.CANCELLED, ready(m).message)
        assertEquals(listOf("DELETE /api/owner/shares/${r.id.hex}", "DELETE /api/owner/shares/${r.id.hex}"), service.requests.map { it.toString() })
    }

    @Test
    fun aLinkThatCannotBeCancelledSendsNothing() {
        val tierOne = record(ShareTier.PRESIGNED, now - 1_000, now + 60_000)
        val elsewhere = record(ShareTier.SERVICE, now - 2_000, host = "other.example")
        val notAllowed = record(ShareTier.SERVICE, now - 3_000)
        model().apply { cancel(tierOne.id) }.apply { cancel(elsewhere.id) }
        model(Parts(site.copy(serviceReady = false))).cancel(notAllowed.id)
        assertEquals(emptyList<Any>(), service.requests.toList())
        for (r in listOf(tierOne, elsewhere, notAllowed)) assertEquals(ShareState.LIVE, stateOf(r.id))
    }

    @Test
    fun cancelAllEndsThisServicesLinksAndLeavesTheOthers() {
        val mine = record(ShareTier.SERVICE, now - 1_000)
        val also = record(ShareTier.SERVICE, now - 2_000, end = now + 60_000)
        val elsewhere = record(ShareTier.SERVICE, now - 3_000, host = "other.example")
        val tierOne = record(ShareTier.PRESIGNED, now - 4_000, now + 60_000)
        model().cancelAll()
        assertEquals(listOf("DELETE /api/owner/shares"), service.requests.map { it.toString() })
        assertTrue(service.revokedBefore > 0)
        assertEquals(ShareState.CANCELLED, stateOf(mine.id))
        assertEquals(ShareState.CANCELLED, stateOf(also.id))
        assertEquals(ShareState.LIVE, stateOf(elsewhere.id))
        assertEquals(ShareState.LIVE, stateOf(tierOne.id))
    }

    @Test
    fun cancelAllNeedsTheServiceAllowed() {
        val r = record(ShareTier.SERVICE, now - 1_000)
        model(Parts(site.copy(serviceReady = false))).cancelAll()
        assertEquals(emptyList<Any>(), service.requests.toList())
        assertEquals(ShareState.LIVE, stateOf(r.id))
    }

    @Test
    fun removeTakesTheLinkOffTheListAndSendsNothing() {
        val a = record(ShareTier.PRESIGNED, now - 1_000, now + 60_000)
        val b = record(ShareTier.SERVICE, now - 2_000)
        val m = model()
        m.remove(a.id)
        assertEquals(listOf(b.id), list().all().map { it.id })
        assertEquals(listOf(b.id), ready(m).records.map { it.id })
        assertEquals(emptyList<Any>(), service.requests.toList())
    }

    @Test
    fun aCancelTheServiceTookIsSaidSoEvenWhenTheListCannotBeSaved() {
        val r = record(ShareTier.SERVICE, now - 1_000)
        val parts = Parts()
        val m = model(parts)
        parts.failEdit = java.io.IOException("no room")
        m.cancel(r.id)
        assertTrue(r.id.hex in service.revoked)
        assertEquals(ShareLinksText.LIST_NOT_UPDATED, ready(m).message)
        assertFalse(ready(m).busy)
    }

    @Test
    fun aFailureOfAnyKindIsSaidAndNeverLeavesThePageBusy() {
        val r = record(ShareTier.PRESIGNED, now - 1_000, now + 60_000)
        val parts = Parts()
        val m = model(parts)
        parts.failEdit = IllegalStateException("a key that fails")
        m.remove(r.id)
        assertEquals(ShareLinksText.NOT_DONE, ready(m).message)
        assertFalse(ready(m).busy)
        assertEquals(listOf(r.id), list().all().map { it.id })
    }

    @Test
    fun anUnreadableListIsSaidAndOnlyThatListCanBeStartedOver() {
        val good = record(ShareTier.PRESIGNED, now - 1_000, now + 60_000)
        // A list that reads is never started over, whatever calls it.
        model().startOver()
        assertEquals(listOf(good.id), list().all().map { it.id })
        val file = File(tmp.root, ShareList.FILE)
        file.writeBytes(ByteArray(80) { 7 })
        val m = model()
        assertTrue(ready(m).unreadable)
        assertEquals(emptyList<Any>(), ready(m).records)
        m.startOver()
        assertFalse(file.exists())
        assertFalse(ready(m).unreadable)
        assertEquals(ShareLinksText.STARTED_OVER, ready(m).message)
        // New links are listed again.
        val next = record(ShareTier.PRESIGNED, now, now + 60_000)
        assertEquals(listOf(next.id), list().all().map { it.id })
        assertEquals(emptyList<Any>(), service.requests.toList())
    }

    @Test
    fun stopEndsACallThatWaitsForTheServiceAndChangesNothing() {
        val r = record(ShareTier.SERVICE, now - 1_000)
        val m = model()
        service.fault = FakeShareService.Fault.Slow(10_000)
        val started = System.nanoTime()
        Thread {
            Thread.sleep(300)
            m.stop()
        }.start()
        m.cancel(r.id)
        assertTrue("ended by Stop, not by the service", System.nanoTime() - started < 5_000_000_000L)
        assertEquals(ShareLinksText.STOPPED, ready(m).message)
        assertEquals(ShareState.LIVE, stateOf(r.id))
    }
}

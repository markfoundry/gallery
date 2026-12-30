@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSite
import com.markfoundry.sealedbucket.net.FakeShareService
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.ShareGateway
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The share site page's rules (sealed-bucket/spec/WEB_SHARING.md section 7): the address is the site's own origin and a token has the service's shape; nothing is
 * sent to the share service before the consent sheet that names its exact host; Test connection asks first; another host asks again; off is saved
 * at once. The registrar is real and talks to the fake service, gated as the phone gates it (the saved site's consent and token, read per request).
 */
class ShareSiteModelTest {
    private val owner = FakeShareService.claim(3)
    private val service = FakeShareService(owner)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val target = "bucket-target"

    @After
    fun stop() {
        scope.cancel()
        service.close()
    }

    /** Saved sites are copies, as a sealed file gives: the model wipes what it reads and what it saved. */
    private inner class Parts(var saved: ShareSite? = null) : SiteParts {
        var failSave = false

        override fun targetId(): String = target
        override fun load(targetId: String): ShareSite? = saved?.takeIf { it.targetId == targetId }?.copy()
        override fun save(site: ShareSite) {
            if (failSave) throw IOException("no room")
            saved = site.copy()
        }

        override fun registrar(targetId: String): ServiceRegistrar? {
            if (saved?.hasToken != true) return null
            val gate = { _: String -> saved?.serviceReady == true }
            return ServiceRegistrar(ShareGateway(LoopbackNet.sharePolicy("127.0.0.1", service.port), LoopbackNet.transport(), gate, { saved?.tokenText() }, FakeShareService.AGENT))
        }
    }

    private fun ShareSite.copy() = ShareSite(viewer, tokenText(), consentHost, targetId)

    private fun model(parts: Parts) = ShareSiteModel(parts, scope, Dispatchers.Unconfined).also { it.load() }

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun thePhonesPartsGiveTheSiteAndTheServiceOfTheDestinationAskedOnly() {
        // The phone's parts over the app's repository, with doors to the fake service. A page that read the destination before another was
        // set up asks for the old one: it gets neither the new destination's site nor its service.
        val config = CloudConfig(host = "s3.example.com", region = "r1", bucket = "photos", prefix = "phone", consentHost = "s3.example.com", consentBucket = "photos")
        val links = CloudSession.repository({ config }, tmp.newFolder(), tmp.newFolder(), FakeDeviceKey()).links { h, c, t ->
            ShareGateway(LoopbackNet.sharePolicy("127.0.0.1", service.port), LoopbackNet.transport(), { c.allows(h) }, t, FakeShareService.AGENT)
        }
        val parts = siteParts({ links }) { CloudSession.destinationOf(config)?.targetId }
        val now = checkNotNull(parts.targetId())
        parts.save(ShareSite("https://viewer.example", owner, "viewer.example", now))
        val before = "cloud:s3.example.com/old/phone/"
        assertNull("another destination's site", parts.load(before))
        assertNull("another destination's service", parts.registrar(before))
        assertEquals(owner, parts.load(now)?.tokenText())
        checkNotNull(parts.registrar(now)).ping()
        assertEquals(1, service.requests.size)
    }

    @Test
    fun theAddressIsTheSitesOwnOriginAndATokenHasTheServicesShape() {
        assertEquals(SiteCheck.Problems(ShareLinksText.ADDRESS_EMPTY, null), ShareSiteModel.check(" ", ""))
        for (bad in listOf("https://viewer.example/path", "http://viewer.example", "viewer.example:8443", "192.168.1.2", "localhost", "user@viewer.example", "https://viewer.example/?a=1")) {
            assertEquals(bad, SiteCheck.Problems(ShareLinksText.ADDRESS_BAD, null), ShareSiteModel.check(bad, ""))
        }
        assertEquals(SiteCheck.Problems(null, ShareLinksText.TOKEN_BAD), ShareSiteModel.check("viewer.example", "short"))
        val ok = ShareSiteModel.check(" https://viewer.example/ ", " $owner ") as SiteCheck.Ok
        assertEquals("https://viewer.example", ok.viewer)
        assertEquals(owner, ok.token)
        assertNull((ShareSiteModel.check("viewer.example", "") as SiteCheck.Ok).token)
        assertFalse(ok.toString().contains(owner))
    }

    @Test
    fun aTokenSavedForAHostNotAllowedYetAsksForThatHostAndSendsNothingBeforeAllow() {
        val parts = Parts()
        val m = model(parts)
        assertTrue(m.save("viewer.example", owner))
        assertEquals(owner, parts.saved!!.tokenText())
        assertEquals("", parts.saved!!.consentHost)
        assertEquals("viewer.example", m.state.value.asking)
        assertTrue(service.requests.isEmpty())
        // Allow: consent for that host, then the test it was asked for.
        m.allow()
        assertEquals("viewer.example", parts.saved!!.consentHost)
        assertEquals(listOf("GET /api/owner/ping"), service.requests.map { it.toString() })
        assertEquals(ShareLinksText.tested(null), m.state.value.message)
        assertTrue(m.state.value.facts!!.serviceReady)
    }

    @Test
    fun notNowSendsNothingAndTestConnectionAsksAgainFirst() {
        val parts = Parts()
        val m = model(parts)
        m.save("viewer.example", owner)
        m.notNow()
        assertNull(m.state.value.asking)
        m.test()
        assertEquals("viewer.example", m.state.value.asking)
        m.notNow()
        assertTrue(service.requests.isEmpty())
        assertEquals("", parts.saved!!.consentHost)
    }

    @Test
    fun anotherHostKeepsTheTokenClearsTheConsentAndAsksAgain() {
        val parts = Parts(ShareSite("https://viewer.example", owner, "viewer.example", target))
        val m = model(parts)
        assertTrue(m.state.value.facts!!.serviceReady)
        m.save("other.example", "")
        assertEquals("https://other.example", parts.saved!!.viewer)
        assertEquals(owner, parts.saved!!.tokenText())
        assertEquals("", parts.saved!!.consentHost)
        assertEquals("other.example", m.state.value.asking)
        // The same host again keeps what was allowed.
        assertEquals("viewer.example", ShareSiteModel.merged(ShareSite("https://viewer.example", owner, "viewer.example", target), SiteCheck.Ok("https://viewer.example", null), target).consentHost)
    }

    @Test
    fun allowIsForTheHostTheSheetNamedOnly() {
        val parts = Parts()
        val m = model(parts)
        m.save("viewer.example", owner)
        // The site moved to another host while the sheet was open (another screen): Allow does not give that host consent.
        parts.saved = ShareSite("https://other.example", owner, "", target)
        m.allow()
        assertEquals("", parts.saved!!.consentHost)
        assertTrue(service.requests.isEmpty())
    }

    @Test
    fun turningTheServiceOffIsSavedAtOnceAndTheNextRequestIsRefused() {
        val parts = Parts(ShareSite("https://viewer.example", owner, "viewer.example", target))
        val m = model(parts)
        val registrar = parts.registrar(target)!!
        m.setService(false)
        assertEquals("", parts.saved!!.consentHost)
        assertFalse(m.state.value.facts!!.serviceReady)
        // A registrar made before reads the consent again for its next request.
        val why = runCatching { registrar.ping() }.exceptionOrNull() as com.markfoundry.sealedbucket.backup.cloud.share.ServiceFailed
        assertEquals(ServiceWhy.NOT_ALLOWED, why.why)
        assertTrue(service.requests.isEmpty())
        // On again goes through the sheet.
        m.setService(true)
        assertEquals("viewer.example", m.state.value.asking)
    }

    @Test
    fun aFailedTestSaysWhyAndRemovingTheTokenKeepsTheAddress() {
        val parts = Parts(ShareSite("https://viewer.example", owner, "viewer.example", target))
        val m = model(parts)
        service.fault = FakeShareService.Fault.Status(401, "{\"error\":\"unauthorized\"}")
        m.test()
        assertEquals(ShareLinksText.tested(ServiceWhy.TOKEN_REFUSED), m.state.value.message)
        m.removeToken()
        assertFalse(parts.saved!!.hasToken)
        assertEquals("https://viewer.example", parts.saved!!.viewer)
        assertEquals(ShareLinksText.TOKEN_REMOVED, m.state.value.message)
        assertFalse(m.state.value.facts!!.hasToken)
    }

    @Test
    fun aSiteThatCouldNotBeSavedSaysSoAndKeepsTheOldOne() {
        val parts = Parts(ShareSite("https://viewer.example", null, "", target))
        val m = model(parts)
        parts.failSave = true
        m.save("other.example", "")
        assertEquals(ShareLinksText.SAVE_FAILED, m.state.value.message)
        assertEquals("viewer.example", m.state.value.facts!!.host)
        assertNull(m.state.value.asking)
    }
}

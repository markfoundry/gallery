package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.ShareStores
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ShareEngineKit
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSite
import com.markfoundry.sealedbucket.net.FakeShareService
import com.markfoundry.sealedbucket.net.LoopbackNet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [ShareSiteModelTest] with the share service the engine's, as on the phone, and the phone's own parts over the app's repository. */
class ShareSiteModelRustTest : ShareSiteModelTest() {
    override val agent = ShareEngineKit.AGENT
    private val kit by lazy { ShareEngineKit(tmp.newFolder(), FakeDeviceKey(), service.port) }

    /** The kit's sealed file is the engine's: the site is written there for the kit's destination. */
    override fun stored(site: ShareSite) = kit.save(site.tokenText(), consent = site.consentHost == ShareEngineKit.HOST)

    override fun registrarOver(saved: () -> ShareSite?): ServiceRegistrar {
        saved()?.let(::stored)
        return kit.service()
    }

    @Test
    fun thePhonesPartsGiveTheSiteAndTheServiceOfTheDestinationAskedOnly() {
        // The phone's parts over the app's repository. A page that read the destination before another was set up asks for the old one: it
        // gets neither the new destination's site nor its service. The fake takes only the app's own `User-Agent`, which the engine sends.
        FakeShareService(owner, ShareStores.USER_AGENT).use { phone ->
            val config = CloudConfig(host = "s3.example.com", region = "r1", bucket = "photos", prefix = "phone", consentHost = "s3.example.com", consentBucket = "photos")
            val repository = CloudSession.repository({ config }, tmp.newFolder(), tmp.newFolder(), FakeDeviceKey(), transports = { LoopbackNet.named(ShareEngineKit.HOST, phone.port) })
            val links = repository.links(ShareStores.doors)
            val parts = siteParts({ links }) { CloudSession.destinationOf(config)?.targetId }
            val now = checkNotNull(parts.targetId())
            parts.save(ShareSite("https://viewer.example", owner, "viewer.example", now))
            val before = "cloud:s3.example.com/old/phone/"
            assertNull("another destination's site", parts.load(before))
            assertNull("another destination's service", parts.registrar(before))
            assertEquals(owner, parts.load(now)?.tokenText())
            checkNotNull(parts.registrar(now)).ping()
            assertEquals(1, phone.requests.size)
            assertEquals(emptyList<String>(), phone.problems)
        }
    }
}

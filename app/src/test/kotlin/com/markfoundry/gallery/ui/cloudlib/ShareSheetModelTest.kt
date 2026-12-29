package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.library.LibraryKit
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import com.markfoundry.gallery.backup.cloud.share.ServiceFailed
import com.markfoundry.gallery.backup.cloud.share.ServiceRegistrar
import com.markfoundry.gallery.backup.cloud.share.ServiceWhy
import com.markfoundry.gallery.backup.cloud.share.ShareCreated
import com.markfoundry.gallery.backup.cloud.share.ShareExpiry
import com.markfoundry.gallery.backup.cloud.share.ShareExpiry.Fixed
import com.markfoundry.gallery.backup.cloud.share.ShareFailed
import com.markfoundry.gallery.backup.cloud.share.ShareId
import com.markfoundry.gallery.backup.cloud.share.ShareLink
import com.markfoundry.gallery.backup.cloud.share.ShareRecord
import com.markfoundry.gallery.backup.cloud.share.ShareRegistrar
import com.markfoundry.gallery.backup.cloud.share.ShareRegistrationFailed
import com.markfoundry.gallery.backup.cloud.share.ShareRequest
import com.markfoundry.gallery.backup.cloud.share.ShareTier
import com.markfoundry.gallery.net.FakeShareService
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ShareGateway
import com.markfoundry.gallery.net.ShareGatewayTest
import com.markfoundry.gallery.net.SharePolicy
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The share sheet's steps (docs/WEB_SHARING.md section 7) on fakes: the site first, the items in the bucket, more than 500 said plainly, private
 * folders asked with a count, the tier's choices and custom bounds, the request "Create link" makes, a failed registration that offers (never makes) a
 * tier 1 link with a new id, a stop, and mobile data. Everything runs on the caller's thread ([Dispatchers.Unconfined]).
 */
class ShareSheetModelTest {
    private val owner = ShareGatewayTest.token(7)
    private val service = FakeShareService(owner)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val viewer = "https://viewer.example"
    private val now = 1_767_004_200_000L

    @After
    fun stop() {
        scope.cancel()
        service.close()
    }

    private class Asked(val request: ShareRequest, val service: ShareRegistrar?, val failed: ShareRegistrationFailed?)

    private inner class Maker(var found: List<CloudEntry>?) : ShareMaker {
        val asked = CopyOnWriteArrayList<Asked>()
        var answer: (ShareRequest, () -> Boolean) -> MadeLink = { r, _ -> made(r) }
        var progress: List<Int> = emptyList()

        override suspend fun entries(ids: List<String>): List<CloudEntry>? = found?.filter { it.id in ids }

        override fun make(request: ShareRequest, service: ShareRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, stop: () -> Boolean): MadeLink {
            asked += Asked(request, service, failed)
            for (p in this.progress) progress(p, request.items.size)
            return answer(request, stop)
        }
    }

    private fun made(r: ShareRequest): MadeLink {
        val id = ShareId.random { ByteArray(it) { 3 } }
        val s = ByteArray(32) { 4 }
        val link = if (r.tier == ShareTier.PRESIGNED) ShareLink.presigned(r.viewer, s, id, "https://b.example/bucket/${id.objectName}") else ShareLink.service(r.viewer, s, id)
        val end = r.expiry.endMs(now)
        return MadeLink(ShareCreated(link, ShareRecord(id, s, r.tier, now, end, r.items.size, 0, link.text, if (r.tier == ShareTier.SERVICE) "viewer.example" else null), end), listed = true)
    }

    private val registrars = CopyOnWriteArrayList<ServiceRegistrar>()

    private fun model(maker: Maker, site: SiteNow? = SiteNow(viewer, serviceReady = false), private: Set<String> = emptySet(), ids: List<String> = maker.found.orEmpty().map { it.id }) =
        ShareSheetModel(
            ShareSheetParts(
                maker, { site },
                {
                    ServiceRegistrar(ShareGateway(SharePolicy.forLocalService("127.0.0.1", service.port), JdkTransport(allowCleartext = true), { true }, { owner }), log = {})
                        .also { registrars += it }
                },
                { it.id in private },
            ),
            ids, scope, { now }, Dispatchers.Unconfined,
        ).also { it.start() }

    private fun entries(n: Int, videos: Int = 0) = (1..n).map { LibraryKit.entry(it, mime = if (it <= videos) "video/mp4" else "image/jpeg") }

    @Test
    fun withoutASiteTheSheetSaysSetUpFirstAndReadsNoItem() {
        var asked = 0
        val maker = object : ShareMaker {
            override suspend fun entries(ids: List<String>): List<CloudEntry>? = null.also { asked++ }
            override fun make(request: ShareRequest, service: ShareRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, stop: () -> Boolean) = error("made")
        }
        val m = ShareSheetModel(ShareSheetParts(maker, { null }, { null }, { false }), listOf("a"), scope, { now }, Dispatchers.Unconfined).also { it.start() }
        assertEquals(SheetStep.NoSite, m.step.value)
        assertEquals(0, asked)
    }

    @Test
    fun itemsNotInTheBucketNoSessionAndMoreThan500AreSaidPlainly() {
        assertEquals(SheetStep.NoneInBucket, model(Maker(emptyList()), ids = listOf("x")).step.value)
        assertEquals(SheetStep.NoSession, model(Maker(null), ids = listOf("x")).step.value)
        val many = entries(501)
        assertEquals(SheetStep.TooMany(501), model(Maker(many)).step.value)
        assertEquals(SheetStep.Choose(ShareTier.PRESIGNED, 500, 0), model(Maker(many.take(500))).step.value)
        assertEquals("A link holds at most 500 items, and 501 are chosen. Choose fewer and try again.", ShareWords.tooMany(501, 500))
    }

    @Test
    fun itemsFromPrivateFoldersAskFirstWithACount() {
        val list = entries(5, videos = 1)
        val m = model(Maker(list), private = setOf(list[1].id, list[2].id, list[4].id))
        assertEquals(SheetStep.AskPrivate(3, 5), m.step.value)
        m.create()
        assertTrue("nothing is made before the answer", m.step.value is SheetStep.AskPrivate)
        m.confirmPrivate()
        assertEquals(SheetStep.Choose(ShareTier.PRESIGNED, 4, 1), m.step.value)
        assertEquals("3 of these items are from a private folder. Share them?", ShareWords.privateAsk(3, 5))
        assertEquals("This item is from a private folder. Share it?", ShareWords.privateAsk(1, 1))
        assertEquals("1 of these items is from a private folder. Share it?", ShareWords.privateAsk(1, 4))
    }

    @Test
    fun theChoicesFollowTheTierAndTheDefaultIsOneDay() {
        val tier1 = ShareSheetModel.choices(ShareTier.PRESIGNED)
        assertEquals(listOf("1 hour", "8 hours", "1 day", "7 days", "Custom"), tier1.map { if (it is ExpiryChoice.Fixed) ShareWords.choiceLabel(it.fixed) else ShareWords.CUSTOM })
        val tier2 = ShareSheetModel.choices(ShareTier.SERVICE)
        assertEquals(listOf("1 hour", "8 hours", "1 day", "7 days", "30 days", "90 days", "1 year", "No expiry", "Custom"), tier2.map { if (it is ExpiryChoice.Fixed) ShareWords.choiceLabel(it.fixed) else ShareWords.CUSTOM })
        assertEquals(ExpiryChoice.Fixed(Fixed.DAY_1), SheetForm().choice)
        assertEquals(SheetStep.Choose(ShareTier.SERVICE, 2, 0), model(Maker(entries(2)), SiteNow(viewer, serviceReady = true)).step.value)
    }

    @Test
    fun aCustomTimeIsAWholeNumberOfHoursOrDaysWithinTheTiersBound() {
        fun custom(n: String, unit: CustomUnit, tier: ShareTier) = ShareSheetModel.expiryOf(SheetForm(ExpiryChoice.Custom, n, unit), tier)
        assertEquals(null to ShareWords.NOT_A_NUMBER, custom("", CustomUnit.DAYS, ShareTier.PRESIGNED))
        assertEquals(null to ShareWords.NOT_A_NUMBER, custom("0", CustomUnit.HOURS, ShareTier.PRESIGNED))
        assertEquals(null to ShareWords.NOT_A_NUMBER, custom("1.5", CustomUnit.HOURS, ShareTier.PRESIGNED))
        assertEquals(7 * 24 * 60L, (custom("7", CustomUnit.DAYS, ShareTier.PRESIGNED).first as ShareExpiry.Custom).minutes)
        assertEquals(168 * 60L, (custom("168", CustomUnit.HOURS, ShareTier.PRESIGNED).first as ShareExpiry.Custom).minutes)
        assertEquals(null to ShareWords.tooLong(ShareTier.PRESIGNED), custom("169", CustomUnit.HOURS, ShareTier.PRESIGNED))
        assertEquals(null to ShareWords.tooLong(ShareTier.PRESIGNED), custom("8", CustomUnit.DAYS, ShareTier.PRESIGNED))
        assertEquals(365 * 24 * 60L, (custom("365", CustomUnit.DAYS, ShareTier.SERVICE).first as ShareExpiry.Custom).minutes)
        assertEquals(null to ShareWords.tooLong(ShareTier.SERVICE), custom("366", CustomUnit.DAYS, ShareTier.SERVICE))
        assertEquals("a service time without the service", null to ShareWords.tooLong(ShareTier.PRESIGNED), ShareSheetModel.expiryOf(SheetForm(ExpiryChoice.Fixed(Fixed.DAYS_30)), ShareTier.PRESIGNED))
        assertEquals("A link without your share service works for at most 7 days.", ShareWords.tooLong(ShareTier.PRESIGNED))
    }

    @Test
    fun createLinkAsksForExactlyWhatWasChosenAndATierOneLinkAsksNoService() {
        val list = entries(3)
        val maker = Maker(list).apply { progress = listOf(1, 2, 3) }
        val m = model(maker)
        m.edit { it.copy(choice = ExpiryChoice.Fixed(Fixed.HOURS_8), title = "  Beach  ") }
        assertEquals(now - Math.floorMod(now, 1000L) + 8 * 3_600_000L, m.endMsNow())
        m.create()
        val asked = maker.asked.single()
        assertEquals(list, asked.request.items)
        assertEquals(Fixed.HOURS_8, asked.request.expiry)
        assertEquals(ShareTier.PRESIGNED, asked.request.tier)
        assertEquals(viewer, asked.request.viewer)
        assertEquals("Beach", asked.request.title)
        assertFalse(asked.request.allowMetered)
        assertNull("no service for a tier 1 link", asked.service)
        assertTrue(registrars.isEmpty())
        val done = m.step.value as SheetStep.Made
        assertEquals(ShareTier.PRESIGNED, done.tier)
        assertTrue(done.link.startsWith("$viewer/#1."))
        assertTrue(service.requests.isEmpty())
    }

    @Test
    fun aFailedRegistrationOffersATierOneLinkAndMakesItOnlyWhenTapped() {
        val maker = Maker(entries(2))
        val failedId = ShareId.random { ByteArray(it) { 9 } }
        maker.answer = { r, _ -> if (r.tier == ShareTier.SERVICE) throw ShareRegistrationFailed(failedId, ServiceFailed(ServiceWhy.TOKEN_REFUSED)) else made(r) }
        val m = model(maker, SiteNow(viewer, serviceReady = true))
        m.edit { it.copy(choice = ExpiryChoice.Fixed(Fixed.DAYS_90)) }
        m.create()
        val offer = m.step.value as SheetStep.Offer
        assertEquals(ServiceWhy.TOKEN_REFUSED, offer.why)
        assertEquals("90 days is past tier 1: 7 days, its longest", Fixed.DAYS_7, offer.expiry)
        assertEquals("never silently: one try, the tier 2 one", 1, maker.asked.size)
        assertTrue(maker.asked.single().service != null)
        m.fallBack()
        assertEquals(2, maker.asked.size)
        val back = maker.asked[1]
        assertEquals(ShareTier.PRESIGNED, back.request.tier)
        assertEquals(Fixed.DAYS_7, back.request.expiry)
        assertEquals("the failed id goes with it, for its best-effort cancel", failedId, back.failed!!.id)
        assertTrue(back.service != null)
        assertEquals(ShareTier.PRESIGNED, (m.step.value as SheetStep.Made).tier)
        val words = ShareWords.fallBackOffer(ServiceWhy.TOKEN_REFUSED, offer.endMs, now, java.time.ZoneId.of("Europe/London"), java.util.Locale.UK)
        assertTrue(words, words.contains("cannot be cancelled early") && words.contains("at most 7 days") && words.contains("it refused the owner token"))
        // A choice tier 1 allows is kept as it is.
        assertEquals(Fixed.HOURS_8, ShareSheetModel.fallBackExpiry(Fixed.HOURS_8))
        assertEquals(Fixed.DAYS_7, ShareSheetModel.fallBackExpiry(Fixed.NEVER))
        assertEquals(Fixed.DAYS_7, ShareSheetModel.fallBackExpiry(ShareExpiry.custom(200 * 24 * 60L, ShareTier.SERVICE)!!))
    }

    @Test
    fun aStopEndsTheRunAndARegistrationItCutOffIsCancelledAgain() {
        val maker = Maker(entries(1))
        val cut = ShareId.random { ByteArray(it) { 5 } }
        lateinit var m: ShareSheetModel
        maker.answer = { _, stop ->
            m.stop()
            assertTrue("the creator sees the stop", stop())
            throw ShareRegistrationFailed(cut, ServiceFailed(ServiceWhy.STOPPED))
        }
        m = model(maker, SiteNow(viewer, serviceReady = true))
        m.create()
        assertEquals(ShareWords.failed(ShareFailed(OpenWhy.CLOSED)), (m.step.value as SheetStep.Failed).message)
        assertTrue("the run's own registrar was stopped too", registrars.size >= 2)
        assertTrue("cancelled through a registrar of its own", cut.hex in service.revoked)
    }

    @Test
    fun mobileDataIsAskedAndTheSameLinkIsMadeAgainWithTheTap() {
        val maker = Maker(entries(2))
        maker.answer = { r, _ -> if (!r.allowMetered) throw ShareFailed(OpenWhy.NEEDS_METERED) else made(r) }
        val m = model(maker)
        m.create()
        val f = m.step.value as SheetStep.Failed
        assertTrue(f.metered)
        m.useMobileData()
        assertTrue(maker.asked[1].request.allowMetered)
        assertTrue(m.step.value is SheetStep.Made)
    }

    @Test
    fun aFailureSaysWhyAndTryAgainGoesBackToTheChoices() {
        val maker = Maker(entries(2))
        maker.answer = { _, _ -> throw ShareFailed(OpenWhy.UNREACHABLE) }
        val m = model(maker)
        m.create()
        assertEquals("The bucket could not be reached. Try again.", (m.step.value as SheetStep.Failed).message)
        m.again()
        assertTrue(m.step.value is SheetStep.Choose)
        maker.answer = { _, _ -> throw IOException("not one of ours") }
        m.create()
        assertEquals("never left on the progress", ShareWords.COULD_NOT, (m.step.value as SheetStep.Failed).message)
    }

    @Test
    fun aServiceGoneSinceTheSheetOpenedOffersATierOneLinkWithoutAskingIt() {
        val maker = Maker(entries(1))
        val m = ShareSheetModel(ShareSheetParts(maker, { SiteNow(viewer, serviceReady = true) }, { null }, { false }), maker.found!!.map { it.id }, scope, { now }, Dispatchers.Unconfined).also { it.start() }
        m.create()
        assertEquals(ServiceWhy.NO_TOKEN, (m.step.value as SheetStep.Offer).why)
        assertTrue(maker.asked.isEmpty())
        m.fallBack()
        assertEquals(ShareTier.PRESIGNED, maker.asked.single().request.tier)
        assertNull(maker.asked.single().failed)
    }
}

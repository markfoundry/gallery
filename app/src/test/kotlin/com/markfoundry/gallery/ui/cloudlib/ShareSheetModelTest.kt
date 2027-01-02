@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryKit
import com.markfoundry.sealedbucket.backup.cloud.library.MadeLink
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ShareMaker
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareCoreKit
import com.markfoundry.sealedbucket.backup.cloud.share.ShareCreated
import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry
import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry.Fixed
import com.markfoundry.sealedbucket.backup.cloud.share.ShareFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareLink
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRegistrationFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRequest
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import com.markfoundry.sealedbucket.net.FakeShareService
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.ShareGateway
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
 * The share sheet's steps (sealed-bucket/spec/WEB_SHARING.md section 7) on fakes: the site first, the items in the bucket, more than 500 said plainly, private
 * folders asked with a count, the tier's choices and custom bounds, the request "Create link" makes, a failed registration that offers (never makes) a
 * tier 1 link with a new id, a stop, and mobile data. Everything runs on the caller's thread ([Dispatchers.Unconfined]). The Kotlin share
 * service here, the engine's in [ShareSheetModelRustTest].
 */
open class ShareSheetModelTest {
    protected val owner = FakeShareService.claim(7)
    /** The one `User-Agent` the service takes. */
    protected open val agent = FakeShareService.AGENT
    protected val service by lazy { FakeShareService(owner, agent) }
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
        var lastProgress: ((Int, Int) -> Unit)? = null

        override suspend fun entries(ids: List<String>): List<CloudEntry>? = found?.filter { it.id in ids }

        override fun make(request: ShareRequest, service: ShareRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, stop: () -> Boolean): MadeLink {
            asked += Asked(request, service, failed)
            lastProgress = progress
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

    private fun model(maker: Maker, site: SiteNow? = SiteNow(viewer, serviceReady = false), private: Set<String> = emptySet(), ids: List<String> = maker.found.orEmpty().map { it.id }, backoff: Long = 10, io: kotlin.coroutines.CoroutineContext = Dispatchers.Unconfined) =
        ShareSheetModel(
            ShareSheetParts(
                maker, { site },
                { registrar().also { registrars += it } },
                { it.id in private },
            ),
            ids, scope, { now }, io, backoff,
        ).also { it.start() }

    protected open fun registrar(): ServiceRegistrar =
        ServiceRegistrar(ShareGateway(LoopbackNet.sharePolicy("127.0.0.1", service.port), LoopbackNet.transport(), { true }, { owner }, FakeShareService.AGENT))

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
        maker.answer = { r, _ -> if (r.tier == ShareTier.SERVICE) throw ShareCoreKit.registrationFailed(failedId, ServiceFailed(ServiceWhy.TOKEN_REFUSED)) else made(r) }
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
            throw ShareCoreKit.registrationFailed(cut, ServiceFailed(ServiceWhy.STOPPED))
        }
        m = model(maker, SiteNow(viewer, serviceReady = true))
        m.create()
        assertEquals(ShareWords.failed(ShareFailed(OpenWhy.CLOSED)), (m.step.value as SheetStep.Failed).message)
        assertTrue("the run's own registrar was stopped too", registrars.size >= 2)
        assertTrue("cancelled through a registrar of its own", cut.hex in service.revoked)
    }

    @Test
    fun closingTheSheetOnARegistrationItCutOffStillCancelsIt() {
        val maker = Maker(entries(1))
        val cut = ShareId.random { ByteArray(it) { 6 } }
        lateinit var m: ShareSheetModel
        maker.answer = { _, _ ->
            m.close()
            throw ShareCoreKit.registrationFailed(cut, ServiceFailed(ServiceWhy.STOPPED))
        }
        // On a real IO thread, as on the phone: the cancelled job's withContext would drop the failure on its way back.
        m = model(maker, SiteNow(viewer, serviceReady = true), io = Dispatchers.IO)
        val until = System.nanoTime() + 5_000_000_000L
        while (m.step.value !is SheetStep.Choose && System.nanoTime() < until) Thread.sleep(20)
        m.create()
        assertTrue("the run started", m.step.value is SheetStep.Working)
        while (cut.hex !in service.revoked && System.nanoTime() < until) Thread.sleep(20)
        assertTrue("cancelled through a registrar of its own, though the sheet's job was cancelled", cut.hex in service.revoked)
    }

    @Test
    fun theFallBacksRegistrarOutlivesItsRunAStopAndTheSheetClosing() {
        val maker = Maker(entries(1))
        val failedId = ShareId.random { ByteArray(it) { 9 } }
        lateinit var m: ShareSheetModel
        maker.answer = { r, _ ->
            if (r.tier == ShareTier.SERVICE) throw ShareCoreKit.registrationFailed(failedId, ServiceFailed(ServiceWhy.UNREACHABLE))
            m.stop()
            made(r)
        }
        m = model(maker, SiteNow(viewer, serviceReady = true))
        m.create()
        m.fallBack()
        m.close()
        // The creator cancels the failed id on a thread of its own that may outlast the call: the registrar it was given still sends that cancel.
        (maker.asked[1].service as ServiceRegistrar).cancel(failedId)
        assertTrue(failedId.hex in service.revoked)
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
        assertEquals("The cloud could not be reached. Try again.", (m.step.value as SheetStep.Failed).message)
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

    @Test
    fun theSheetShowsHowManyItemsAreReadAndADoubleTapOrALateReadChangesNothing() {
        val maker = Maker(entries(3)).apply { progress = listOf(1, 2, 3) }
        lateinit var m: ShareSheetModel
        val seen = mutableListOf<SheetStep>()
        maker.answer = { r, _ ->
            seen += m.step.value
            // A second tap while it works makes nothing more.
            m.create()
            if (maker.asked.size == 1) throw ShareFailed(OpenWhy.UNREACHABLE) else made(r)
        }
        m = model(maker)
        m.create()
        assertEquals(listOf<SheetStep>(SheetStep.Working(3, 3)), seen)
        assertEquals(1, maker.asked.size)
        val failed = m.step.value as SheetStep.Failed
        // A lane that finished its read after the run ended does not put the sheet back on "Reading the items".
        maker.lastProgress!!.invoke(2, 3)
        assertEquals(failed, m.step.value)
    }

    @Test
    fun closingTheSheetStopsTheLinkThatIsBeingMade() {
        val maker = Maker(entries(1))
        lateinit var m: ShareSheetModel
        var stoppedSeen = false
        maker.answer = { r, stop ->
            m.close()
            stoppedSeen = stop()
            made(r)
        }
        m = model(maker)
        m.create()
        assertTrue(stoppedSeen)
    }

    @Test
    fun tryAgainLeavesOutTheItemsTheBucketNoLongerHasOrThatFailTheirCheck() {
        val list = entries(4)
        val maker = Maker(list)
        maker.answer = { r, _ -> if (maker.asked.size == 1) throw ShareFailed(OpenWhy.MISSING, missing = listOf(list[0].id), damaged = listOf(list[2].id)) else made(r) }
        val m = model(maker)
        m.create()
        assertTrue((m.step.value as SheetStep.Failed).message.endsWith("Try again to share the others without it."))
        m.again()
        assertEquals(SheetStep.Choose(ShareTier.PRESIGNED, 2, 0), m.step.value)
        m.create()
        assertEquals(listOf(list[1], list[3]), maker.asked[1].request.items)
        // When nothing is left, it says the bucket has none of them.
        val only = entries(1)
        val gone = Maker(only).apply { answer = { _, _ -> throw ShareFailed(OpenWhy.MISSING, missing = listOf(only[0].id)) } }
        val g = model(gone)
        g.create()
        g.again()
        assertEquals(SheetStep.NoneInBucket, g.step.value)
    }

    /** The wait between retries resumes off the test thread: the step once it is no longer Working. */
    private fun settled(m: ShareSheetModel): SheetStep {
        val end = System.nanoTime() + 5_000_000_000L
        while (m.step.value is SheetStep.Working && System.nanoTime() < end) Thread.sleep(10)
        return m.step.value
    }

    /** A tier 2 make as the creator does it: a new id each run, registered through the run's own registrar, a failure wrapped as the creator wraps it. */
    private fun registering(maker: Maker, seen: MutableList<ShareId>): (ShareRequest, () -> Boolean) -> MadeLink = { r, _ ->
        val id = ShareId.random { ByteArray(it) { (seen.size + 40).toByte() } }
        seen += id
        try {
            maker.asked.last().service!!.register(id, 0, listOf(id.objectName))
        } catch (e: ServiceFailed) {
            throw ShareCoreKit.registrationFailed(id, e)
        }
        made(r)
    }

    @Test
    fun aRetryAnswerMakesTheLinkAgainWithANewIdACoupleOfTimesThenSaysSo() {
        val maker = Maker(entries(1))
        val ids = mutableListOf<ShareId>()
        maker.answer = registering(maker, ids)
        service.retries = 2
        val m = model(maker, SiteNow(viewer, serviceReady = true))
        m.create()
        assertEquals(ShareTier.SERVICE, (settled(m) as SheetStep.Made).tier)
        assertEquals("three makes, each with its own id", 3, ids.toSet().size)
        assertEquals(listOf("PUT", "PUT", "PUT"), service.requests.map { it.method })
        assertEquals("never the same id again", ids.map { "/api/owner/shares/${it.hex}" }, service.requests.map { it.path })
        assertEquals(setOf(ids.last().hex), service.shares.keys)
        // More than a couple: the sheet says so in plain words and offers a tier 1 link, never one made silently.
        val again = Maker(entries(1))
        val more = mutableListOf<ShareId>()
        again.answer = registering(again, more)
        service.retries = 5
        val n = model(again, SiteNow(viewer, serviceReady = true))
        n.create()
        val offer = settled(n) as SheetStep.Offer
        assertEquals(ServiceWhy.RETRY, offer.why)
        assertEquals(1 + ShareSheetModel.MAX_RETRIES, more.size)
        assertTrue(ShareWords.fallBackOffer(ServiceWhy.RETRY, offer.endMs, now).contains("asked to try again in a moment"))
    }
}

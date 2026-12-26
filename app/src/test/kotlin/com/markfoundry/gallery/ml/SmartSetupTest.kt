package com.markfoundry.gallery.ml

import com.markfoundry.gallery.settings.AppSettings
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSetupTest {
    private val models = ModelCatalog.all
    private val none: (CatalogModel) -> Boolean = { false }

    private fun model(id: String, vararg sizes: Long, host: String = "huggingface.co") = CatalogModel(
        id = id, title = id, purpose = "", licenceFile = "licence_apache_2_0", licenceName = "Apache", dir = "models/$id",
        files = sizes.mapIndexed { i, b -> ModelFile("f$i.bin", b, "0".repeat(64), "https://$host/$id/f$i.bin") },
        requiredFor = emptyList(),
    )

    // Consent for all

    @Test
    fun aYesAllowsEveryModelOfTheCatalogueAndNoneIsMissed() {
        val allowed = SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).consent(ModelConsent())
        for (m in models) assertTrue(m.id, allowed.allows(m.consentKey))
        assertEquals(models.map { it.consentKey }.toSet(), allowed.models)
        assertTrue("the catalogue has the three models", models.size >= 3)
    }

    @Test
    fun aYesUsesTheCatalogueSoANewModelIsAskedForToo() {
        val extra = model("extra", 1_000)
        val allowed = SmartSetup.plan(SetupAnswer.DOWNLOAD, models + extra, none).consent(ModelConsent())
        assertTrue(allowed.allows(extra.consentKey))
        assertEquals((models + extra).map { it.consentKey }.toSet(), allowed.models)
    }

    @Test
    fun aYesNeverTouchesTheMasterSwitchOrTheMobileDataChoice() {
        val before = ModelConsent(allowAll = false, mobileData = false)
        val after = SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).consent(before)
        assertFalse(after.allowAll)
        assertFalse(after.mobileData)
        // And it leaves them as they were when they were on.
        val on = ModelConsent(allowAll = true, mobileData = true)
        val kept = SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).consent(on)
        assertTrue(kept.allowAll)
        assertTrue(kept.mobileData)
    }

    @Test
    fun aYesIsTheSameAsAnsweringEachSheetWithDownload() {
        val bySheets = models.fold(ModelConsent()) { c, m -> c.accept(m.consentKey) }
        assertEquals(bySheets, SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).consent(ModelConsent()))
        // Models allowed already stay allowed.
        val some = ModelConsent().accept(ModelCatalog.CUTOUT.consentKey)
        assertEquals(bySheets, SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).consent(some))
    }

    // Smart search on only on a yes

    @Test
    fun aYesTurnsSmartSearchOnAndLeavesLiveTextAlone() {
        val before = AppSettings()
        assertFalse(before.smartSearchEnabled)
        val after = SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).settings(before)
        assertTrue(after.smartSearchEnabled)
        assertTrue(after.smartFeaturesAsked)
        assertEquals(before.copy(smartSearchEnabled = true, smartFeaturesAsked = true), after)
        assertTrue("Live Text was on and stays on", after.liveTextEnabled)
        // A person who turned Live Text off keeps their choice.
        assertFalse(SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).settings(before.copy(liveTextEnabled = false)).liveTextEnabled)
    }

    @Test
    fun notNowWritesNothingButAsked() {
        val settings = AppSettings(amoled = true)
        val plan = SmartSetup.plan(SetupAnswer.NOT_NOW, models, none)
        assertEquals(settings.copy(smartFeaturesAsked = true), plan.settings(settings))
        assertFalse("Smart search stays off", plan.settings(settings).smartSearchEnabled)
        val consent = ModelConsent().accept(ModelCatalog.OCR.consentKey)
        assertEquals("no consent is written or withdrawn", consent, plan.consent(consent))
        assertEquals(ModelConsent(), plan.consent(ModelConsent()))
        assertTrue("nothing is queued", plan.enqueue.isEmpty())
    }

    // Writing

    @Test
    fun theConsentIsWrittenBeforeTheStepIsAnsweredAndBeforeAnyDownload() {
        val events = mutableListOf<String>()
        val plan = SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none)
        SmartSetup.apply(
            plan,
            writeConsent = { change -> events += "consent:" + models.all { change(ModelConsent()).allows(it.consentKey) } },
            afterConsent = { events += "asked" },
            enqueue = { events += "download:${it.id}" },
        )
        assertEquals(listOf("consent:true", "asked") + plan.enqueue.map { "download:${it.id}" }, events)
        assertEquals(3, plan.enqueue.size)
    }

    // Order

    @Test
    fun theDownloadsRunSmallestFirstCutoutLiveTextThenSmartSearch() {
        val order = SmartSetup.plan(SetupAnswer.DOWNLOAD, models, none).enqueue
        assertEquals(listOf(ModelCatalog.CUTOUT, ModelCatalog.OCR, ModelCatalog.CLIP), order)
        assertEquals(order.map { it.totalBytes }, order.map { it.totalBytes }.sorted())
    }

    @Test
    fun theOrderFollowsTheSizesNotTheListOrder() {
        val big = model("big", 900)
        val small = model("small", 10)
        val middle = model("middle", 100, 200)
        assertEquals(listOf(small, middle, big), SmartSetup.queueOrder(listOf(big, middle, small)))
        assertEquals(listOf(small, middle, big), SmartSetup.queueOrder(listOf(small, big, middle)))
        // Same size: by id, so it is the same every time.
        val a = model("a", 5)
        val b = model("b", 5)
        assertEquals(listOf(a, b), SmartSetup.queueOrder(listOf(b, a)))
    }

    @Test
    fun onlyModelsThatAreNotOnThePhoneAreQueued() {
        val present = { m: CatalogModel -> m === ModelCatalog.OCR }
        val plan = SmartSetup.plan(SetupAnswer.DOWNLOAD, models, present)
        assertEquals(listOf(ModelCatalog.CUTOUT, ModelCatalog.CLIP), plan.enqueue)
        // But the permission is still recorded for every one of them.
        assertTrue(plan.consent(ModelConsent()).allows(ModelCatalog.OCR.consentKey))
        assertTrue(SmartSetup.plan(SetupAnswer.DOWNLOAD, models) { true }.enqueue.isEmpty())
    }

    // The skip rule

    @Test
    fun theStepAsksOnlyForModelsThatAreNeitherPresentNorAllowed() {
        val all = ModelConsent()
        assertEquals(models, SmartSetup.toAsk(models, all) { false })
        assertTrue("every model present", SmartSetup.toAsk(models, all) { true }.isEmpty())
        val everyOneAllowed = SmartSetup.allowAll(ModelConsent(), models)
        assertTrue("every model allowed on its own sheet", SmartSetup.toAsk(models, everyOneAllowed) { false }.isEmpty())
        assertTrue("the master switch counts", SmartSetup.toAsk(models, ModelConsent(allowAll = true)) { false }.isEmpty())
        // A mix: one present, one allowed, one missing.
        val mix = ModelConsent().accept(ModelCatalog.CUTOUT.consentKey)
        assertEquals(listOf(ModelCatalog.CLIP), SmartSetup.toAsk(models, mix) { it === ModelCatalog.OCR })
    }

    @Test
    fun anAllowedModelIsNotReadFromTheDisk() {
        val looked = mutableListOf<String>()
        val mix = ModelConsent().accept(ModelCatalog.CUTOUT.consentKey)
        SmartSetup.toAsk(models, mix) { looked += it.id; false }
        assertFalse("hashing a file for a model nobody asks about is wasted", ModelCatalog.CUTOUT.id in looked)
        assertEquals(setOf(ModelCatalog.OCR.id, ModelCatalog.CLIP.id), looked.toSet())
    }

    @Test
    fun aModelWhoseFilesChangedAsksAgain() {
        // The consent key carries the pins: an old yes for other files is not a yes for these.
        val old = ModelConsent().accept("u2netp@0123456789abcdef")
        assertEquals(listOf(ModelCatalog.CUTOUT), SmartSetup.toAsk(listOf(ModelCatalog.CUTOUT), old) { false })
    }

    // The size and the sources

    @Test
    fun theSizeIsTheCatalogueSumNotATypedNumber() {
        val total = models.sumOf { it.totalBytes }
        assertEquals(total, SmartSetup.totalBytes(models))
        assertEquals("About 175 MB", SmartSetup.sizeLine(models, Locale.US))
        assertTrue(total in 174_500_000..175_499_999)
    }

    @Test
    fun theSizeMovesWithTheCatalogue() {
        assertEquals("About 5.0 MB", SmartSetup.sizeLine(listOf(model("a", 2_000_000), model("b", 3_000_000)), Locale.US))
        assertEquals("About 1.0 GB", SmartSetup.sizeLine(listOf(model("a", 400_000_000), model("b", 600_000_000)), Locale.US))
        assertEquals("About 0 B", SmartSetup.sizeLine(emptyList(), Locale.US))
    }

    @Test
    fun theSourcesAreTheHostsTheCatalogueFetchesFrom() {
        assertEquals("huggingface.co and github.com", SmartSetup.hostsText(models))
        assertEquals("a.example", SmartSetup.hostsText(listOf(model("a", 1, host = "a.example"), model("b", 2, host = "a.example"))))
        assertEquals("a.example, b.example and c.example", SmartSetup.hostsText(listOf(model("a", 1, host = "a.example"), model("b", 2, host = "b.example"), model("c", 3, host = "c.example"))))
        assertEquals("", SmartSetup.hostsText(emptyList()))
    }
}

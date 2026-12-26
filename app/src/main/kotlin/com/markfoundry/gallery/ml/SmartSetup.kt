package com.markfoundry.gallery.ml

import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.settings.AppSettings
import java.util.Locale

/** The two answers of the setup step "One download for the smart features". Back is [NOT_NOW]. */
enum class SetupAnswer { DOWNLOAD, NOT_NOW }

/**
 * What an answer does, worked out before anything is touched: the change to the consent file, the change to the settings
 * and the models to queue, in the order they download. The screen only applies it, so every rule of the step is a unit test
 * on this value.
 */
class SetupPlan(
    val consent: (ModelConsent) -> ModelConsent,
    val settings: (AppSettings) -> AppSettings,
    val enqueue: List<CatalogModel>,
)

/**
 * The first-run step that asks once for every downloadable model (design onboarding-v2). Pure: the catalogue, the consent
 * and what is on disk go in, the plan comes out. One yes allows each model of the catalogue the way its own sheet would
 * ([ModelConsent.accept] per [CatalogModel.consentKey]); it never switches "Allow model downloads" on.
 */
object SmartSetup {
    /** The order the downloads run in: smallest first, so Cutout and Live Text work within seconds and Smart search comes last. */
    fun queueOrder(models: List<CatalogModel> = ModelCatalog.all): List<CatalogModel> =
        models.sortedWith(compareBy<CatalogModel> { it.totalBytes }.thenBy { it.id })

    fun totalBytes(models: List<CatalogModel> = ModelCatalog.all): Long = models.sumOf { it.totalBytes }

    /** "About 175 MB": the catalogue's own sizes added up, never typed in. */
    fun sizeLine(models: List<CatalogModel> = ModelCatalog.all, locale: Locale = Locale.getDefault()): String =
        "About ${SizeFormat.bytes(totalBytes(models), locale)}"

    /** Every host a file is fetched from, in catalogue order, as a person reads a list: "a, b and c". */
    fun hostsText(models: List<CatalogModel> = ModelCatalog.all): String {
        val hosts = models.flatMap { it.hosts }.distinct()
        return when (hosts.size) {
            0 -> ""
            1 -> hosts[0]
            else -> hosts.dropLast(1).joinToString(", ") + " and " + hosts.last()
        }
    }

    /**
     * The models the step would still ask for: neither on the phone nor allowed already (a model allowed on its own sheet, or
     * "Allow model downloads" on, needs no question). Empty means the step has nothing to ask and is skipped.
     * [present] reads the disk (it hashes files), so a model that is allowed is never looked at.
     */
    fun toAsk(models: List<CatalogModel>, consent: ModelConsent, present: (CatalogModel) -> Boolean): List<CatalogModel> =
        models.filter { !consent.allows(it.consentKey) && !present(it) }

    /** Every model allowed, one [ModelConsent.accept] each. The master switch and the mobile data choice stay as they are. */
    fun allowAll(consent: ModelConsent, models: List<CatalogModel> = ModelCatalog.all): ModelConsent =
        models.fold(consent) { c, m -> c.accept(m.consentKey) }

    /** The settings part of [answer]: "asked" always, and Smart search on only for a Download. Independent of the disk. */
    fun settingsFor(answer: SetupAnswer): (AppSettings) -> AppSettings = when (answer) {
        SetupAnswer.DOWNLOAD -> { s -> s.copy(smartFeaturesAsked = true, smartSearchEnabled = true) }
        SetupAnswer.NOT_NOW -> { s -> s.copy(smartFeaturesAsked = true) }
    }

    /**
     * What [answer] does. Download: every model of [models] allowed, Smart search on, "asked" written, and the models that are
     * not on the phone ([present]) queued smallest first. Not now: only "asked" is written; nothing is allowed, queued or
     * switched on, and the features ask on their own sheets when first used.
     */
    fun plan(answer: SetupAnswer, models: List<CatalogModel> = ModelCatalog.all, present: (CatalogModel) -> Boolean): SetupPlan = when (answer) {
        SetupAnswer.DOWNLOAD -> SetupPlan(
            consent = { allowAll(it, models) },
            settings = settingsFor(answer),
            enqueue = queueOrder(models).filterNot(present),
        )
        SetupAnswer.NOT_NOW -> SetupPlan(
            consent = { it },
            settings = settingsFor(answer),
            enqueue = emptyList(),
        )
    }

    /**
     * Applies [plan] in the one order that cannot lose a yes: the consent first, then [afterConsent] (the caller's settings part:
     * "asked", Smart search on), then the downloads. The step ends when "asked" is written, so by then the consent is on disk.
     */
    fun apply(plan: SetupPlan, writeConsent: ((ModelConsent) -> ModelConsent) -> Unit, afterConsent: () -> Unit, enqueue: (CatalogModel) -> Unit) {
        writeConsent(plan.consent)
        afterConsent()
        plan.enqueue.forEach(enqueue)
    }
}

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import com.markfoundry.gallery.backup.cloud.share.ServiceFailed
import com.markfoundry.gallery.backup.cloud.share.ServiceRegistrar
import com.markfoundry.gallery.backup.cloud.share.ServiceWhy
import com.markfoundry.gallery.backup.cloud.share.ShareCreated
import com.markfoundry.gallery.backup.cloud.share.ShareExpiry
import com.markfoundry.gallery.backup.cloud.share.ShareFailed
import com.markfoundry.gallery.backup.cloud.share.ShareManifest
import com.markfoundry.gallery.backup.cloud.share.ShareRegistrar
import com.markfoundry.gallery.backup.cloud.share.ShareRegistrationFailed
import com.markfoundry.gallery.backup.cloud.share.ShareRequest
import com.markfoundry.gallery.backup.cloud.share.ShareTier
import com.markfoundry.gallery.log.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the share sheet asks of a Cloud library visit (docs/WEB_SHARING.md section 7). */
interface ShareMaker {
    /** The entries of [ids] that the bucket's list names, in order; null when the visit has no session now. */
    suspend fun entries(ids: List<String>): List<CloudEntry>?

    /**
     * A link of [request] made over the visit's session, through [service] for tier 2; with [failed], the tier 1 link offered after that registration
     * failed (a new id and `S`, a best-effort cancel of the failed one). Then its record goes in the list of links. Blocking: off the main thread. Throws
     * what [com.markfoundry.gallery.backup.cloud.share.ShareCreator] throws.
     */
    fun make(request: ShareRequest, service: ShareRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, stop: () -> Boolean): MadeLink
}

/** A link that was made; [listed] false: it could not be added to Your links (the sheet says so). */
class MadeLink(val created: ShareCreated, val listed: Boolean)

/** The share site as the sheet needs it, never the token: the viewer's origin, and whether links go through the share service. */
class SiteNow(val viewer: String, val serviceReady: Boolean)

/** The phone's side of the sheet: the visit, the share site, a new registrar for each run (blocking), and the private folders. */
class ShareSheetParts(
    val maker: ShareMaker,
    val site: suspend () -> SiteNow?,
    val registrar: () -> ServiceRegistrar?,
    val isPrivate: (CloudEntry) -> Boolean,
)

/** One choice of "Link works for". */
sealed interface ExpiryChoice {
    data class Fixed(val fixed: ShareExpiry.Fixed) : ExpiryChoice
    data object Custom : ExpiryChoice
}

enum class CustomUnit(val minutes: Long) { HOURS(60), DAYS(24 * 60) }

/** What the owner set on the sheet. */
data class SheetForm(
    val choice: ExpiryChoice = ExpiryChoice.Fixed(ShareExpiry.Fixed.DAY_1),
    val number: String = "",
    val unit: CustomUnit = CustomUnit.DAYS,
    val title: String = "",
)

/** What the sheet shows now. */
sealed interface SheetStep {
    data object Reading : SheetStep
    data object NoSite : SheetStep
    data object NoSession : SheetStep
    data object NoneInBucket : SheetStep
    data class TooMany(val count: Int) : SheetStep
    data class AskPrivate(val privateCount: Int, val total: Int) : SheetStep
    data class Choose(val tier: ShareTier, val photos: Int, val videos: Int) : SheetStep
    data class Working(val done: Int, val total: Int) : SheetStep
    class Made(val link: String, val endMs: Long, val tier: ShareTier, val listed: Boolean) : SheetStep
    class Failed(val message: String, val metered: Boolean = false) : SheetStep
    class Offer(val why: ServiceWhy, val expiry: ShareExpiry, val endMs: Long) : SheetStep
}

/**
 * The share sheet's steps (docs/WEB_SHARING.md section 7): the site first (none: "set up your share site"), the chosen items that are in the bucket (more
 * than 500: said plainly), the private-folder question with a count, the choices of the tier (tier 2 when the service is set up and allowed), "Create link"
 * with progress and Stop, the link, or a plain failure. A tier 2 registration that fails **offers** a tier 1 link of up to 7 days, saying it cannot be
 * cancelled early; it is made only when the owner taps it. Every request runs on [io]; nothing here touches Android.
 */
class ShareSheetModel(
    private val parts: ShareSheetParts,
    private val ids: List<String>,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
    private val retryBackoffMs: Long = RETRY_BACKOFF_MS,
) {
    private val _step = MutableStateFlow<SheetStep>(SheetStep.Reading)
    val step: StateFlow<SheetStep> = _step.asStateFlow()

    private val _form = MutableStateFlow(SheetForm())
    val form: StateFlow<SheetForm> = _form.asStateFlow()

    private var site: SiteNow? = null
    private var entries: List<CloudEntry> = emptyList()
    @Volatile private var running: Run? = null
    private var job: Job? = null

    /** One "Create link" (or its fallback): its Stop, and the tier 2 registrar it holds so Stop also ends a registration that is waiting. */
    private class Run(val stopped: AtomicBoolean = AtomicBoolean(false)) {
        @Volatile var registrar: ServiceRegistrar? = null

        fun stop() {
            stopped.set(true)
            registrar?.stop()
        }
    }

    val tier: ShareTier get() = if (site?.serviceReady == true) ShareTier.SERVICE else ShareTier.PRESIGNED

    fun start() {
        job = scope.launch {
            val s = parts.site()
            if (s == null) {
                _step.value = SheetStep.NoSite
                return@launch
            }
            site = s
            val found = parts.maker.entries(ids)
            entries = found.orEmpty()
            val privateCount = withContext(io) { entries.count(parts.isPrivate) }
            _step.value = when {
                found == null -> SheetStep.NoSession
                entries.isEmpty() -> SheetStep.NoneInBucket
                entries.size > ShareManifest.MAX_ITEMS -> SheetStep.TooMany(entries.size)
                privateCount > 0 -> SheetStep.AskPrivate(privateCount, entries.size)
                else -> choose()
            }
        }
    }

    private fun choose(): SheetStep.Choose {
        val videos = entries.count { it.mime.startsWith("video/") }
        return SheetStep.Choose(tier, entries.size - videos, videos)
    }

    /** "Share them" after the private-folder question. */
    fun confirmPrivate() {
        if (_step.value is SheetStep.AskPrivate) _step.value = choose()
    }

    fun edit(change: (SheetForm) -> SheetForm) = _form.update(change)

    /** Back to the choices from a failure (Try again), without the items the bucket no longer has or that failed their check. */
    fun again() {
        if (_step.value !is SheetStep.Failed && _step.value !is SheetStep.Offer) return
        if (leaveOut.isNotEmpty()) entries = entries.filterNot { it.id in leaveOut }
        leaveOut = emptySet()
        _step.value = if (entries.isEmpty()) SheetStep.NoneInBucket else choose()
    }

    /** The ids the last failure named (missing or damaged in the bucket): Try again leaves them out. */
    private var leaveOut: Set<String> = emptySet()

    /** The end of the chosen time if a link were made now (0: none), or null when the choice is not a time this tier allows. */
    fun endMsNow(): Long? = expiryOf(_form.value, tier).first?.endMs(now())

    /** "Create link". [allowMetered]: the owner's tap for mobile data. */
    fun create(allowMetered: Boolean = false) {
        // Only from the choices: never before the private-folder question is answered.
        if (_step.value !is SheetStep.Choose) return
        val expiry = expiryOf(_form.value, tier).first ?: return
        run(ShareRequest(entries, expiry, tier, site?.viewer ?: return, title(), allowMetered), null)
    }

    /** "Make it without the service": the offered tier 1 link, a new one, after the registration that failed (or a service that is gone). */
    fun fallBack(allowMetered: Boolean = false) {
        val offer = _step.value as? SheetStep.Offer ?: return
        run(ShareRequest(entries, offer.expiry, ShareTier.PRESIGNED, site?.viewer ?: return, title(), allowMetered), failedRegistration)
    }

    /** "Use mobile data" after a failure on mobile data: the same link again, with the tap. */
    fun useMobileData() {
        val last = lastRun ?: return
        if ((_step.value as? SheetStep.Failed)?.metered != true) return
        run(ShareRequest(last.first.items, last.first.expiry, last.first.tier, last.first.viewer, last.first.title, allowMetered = true), last.second)
    }

    private fun title(): String? = _form.value.title.trim().ifEmpty { null }

    /** The registration that failed, kept for the offer (its `S` is already wiped); null when the service was not there to ask. */
    private var failedRegistration: ShareRegistrationFailed? = null
    private var lastRun: Pair<ShareRequest, ShareRegistrationFailed?>? = null

    private fun run(request: ShareRequest, failed: ShareRegistrationFailed?) {
        if (_step.value is SheetStep.Working) return
        val run = Run()
        running = run
        lastRun = request to failed
        _step.value = SheetStep.Working(0, request.items.size)
        job = scope.launch {
            _step.value = try {
                withContext(io) {
                    // A registrar for tier 2, and for the fallback's best-effort cancel of the failed id.
                    val service = if (request.tier == ShareTier.SERVICE || failed != null) parts.registrar() else null
                    // Stop ends a registration that waits; the fallback's cancel runs on the creator's own thread past this run, so its registrar is never stopped.
                    if (request.tier == ShareTier.SERVICE) run.registrar = service
                    if (request.tier == ShareTier.SERVICE && service == null) {
                        // The site changed under the sheet (no token now): nothing was asked of the service, and a tier 1 link is offered.
                        failedRegistration = null
                        val back = fallBackExpiry(request.expiry)
                        return@withContext SheetStep.Offer(ServiceWhy.NO_TOKEN, back, back.endMs(now()))
                    }
                    // A lane that finishes its read after the run ended must not put the sheet back on "Reading the items".
                    val progress = { done: Int, total: Int -> _step.update { if (running === run && !run.stopped.get() && it is SheetStep.Working) SheetStep.Working(done, total) else it } }
                    val made = try {
                        makeRetrying(request, service, failed, progress, run)
                    } catch (e: ShareRegistrationFailed) {
                        // A registration that a stop cut off may have been made: cancelled again, through a registrar of its own, here on the IO
                        // thread, since closing the sheet cancels the job and its failure never comes back from this block.
                        if (cut(e, run)) cancelQuietly(e)
                        throw e
                    }
                    SheetStep.Made(made.created.link.text, made.created.endMs, made.created.link.tier, made.listed)
                }
            } catch (e: CancellationException) {
                run.stop()
                throw e
            } catch (e: ShareRegistrationFailed) {
                val why = (e.cause as? ServiceFailed)?.why ?: ServiceWhy.SERVICE_ERROR
                if (cut(e, run)) {
                    SheetStep.Failed(ShareWords.failed(ShareFailed(OpenWhy.CLOSED)))
                } else {
                    failedRegistration = e
                    val back = fallBackExpiry(request.expiry)
                    SheetStep.Offer(why, back, back.endMs(now()))
                }
            } catch (e: ShareFailed) {
                leaveOut = (e.missing + e.damaged).toSet()
                SheetStep.Failed(ShareWords.failed(e), metered = e.why == OpenWhy.NEEDS_METERED)
            } catch (e: Exception) {
                // Anything else (a list that could not be read, a bug): the sheet still ends in words, never on a spinner.
                Log.w(TAG, "run: not made, ${e.javaClass.simpleName}")
                SheetStep.Failed(ShareWords.COULD_NOT)
            } finally {
                if (running === run) running = null
            }
            Log.i(TAG, "run: ${_step.value.javaClass.simpleName}")
        }
    }

    /**
     * The link, made again with a **new** id and `S` (each make is a new run of the creator) when the service answers "retry" (its clock at or behind the
     * last Cancel all), at most [MAX_RETRIES] times after a short wait that grows; never the same id. Any other failure, a stop, or the last retry is thrown.
     */
    private suspend fun makeRetrying(request: ShareRequest, service: ServiceRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, run: Run): MadeLink {
        var retried = 0
        while (true) {
            try {
                return parts.maker.make(request, service, failed, progress, run.stopped::get)
            } catch (e: ShareRegistrationFailed) {
                if ((e.cause as? ServiceFailed)?.why != ServiceWhy.RETRY || retried >= MAX_RETRIES || run.stopped.get()) throw e
                retried++
                Log.i(TAG, "makeRetrying: again, $retried")
                delay(retryBackoffMs * retried)
                if (run.stopped.get()) throw e
            }
        }
    }

    private fun cut(e: ShareRegistrationFailed, run: Run): Boolean = run.stopped.get() || (e.cause as? ServiceFailed)?.why == ServiceWhy.STOPPED

    private fun cancelQuietly(e: ShareRegistrationFailed) {
        try {
            parts.registrar()?.cancel(e.id)
        } catch (x: java.io.IOException) {
            Log.w(TAG, "cancelQuietly: not cancelled, ${x.javaClass.simpleName}")
        }
    }

    /** Stop: the run ends at its next step, and a request to the service that is waiting ends at once. */
    fun stop() {
        running?.stop()
    }

    /** The sheet went away: a run that is going is stopped. */
    fun close() {
        stop()
        job?.cancel()
    }

    companion object {
        /** A "retry" answer is tried again this many times, with a new id each time. */
        const val MAX_RETRIES = 2
        const val RETRY_BACKOFF_MS = 700L

        private const val TAG = "ShareSheet"

        /** What the title field keeps of [typed]: at most [ShareManifest.MAX_TITLE] (the creator refuses more), never ending in half a character. */
        fun fitTitle(typed: String): String = typed.take(ShareManifest.MAX_TITLE).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

        /** The choices of [tier], in the sheet's order: the fixed times, then Custom. */
        fun choices(tier: ShareTier): List<ExpiryChoice> = ShareExpiry.choices(tier).map { ExpiryChoice.Fixed(it) } + ExpiryChoice.Custom

        /** The time [form] chose for [tier], or null and the words that say why it cannot be (a custom number that is not one, or too long for the tier). */
        fun expiryOf(form: SheetForm, tier: ShareTier): Pair<ShareExpiry?, String?> = when (val c = form.choice) {
            is ExpiryChoice.Fixed -> if (c.fixed.allows(tier)) c.fixed to null else null to ShareWords.tooLong(tier)
            ExpiryChoice.Custom -> {
                val n = form.number.trim().takeIf { t -> t.isNotEmpty() && t.length <= 6 && t.all { it in '0'..'9' } }?.toLong()?.takeIf { it > 0 }
                if (n == null) null to ShareWords.NOT_A_NUMBER else ShareExpiry.custom(n * form.unit.minutes, tier)?.let { it to null } ?: (null to ShareWords.tooLong(tier))
            }
        }

        /** The time of the tier 1 link offered after a failed registration: the one chosen when tier 1 allows it, else 7 days, its longest. */
        fun fallBackExpiry(chosen: ShareExpiry): ShareExpiry = if (chosen.allows(ShareTier.PRESIGNED)) chosen else ShareExpiry.Fixed.DAYS_7
    }
}

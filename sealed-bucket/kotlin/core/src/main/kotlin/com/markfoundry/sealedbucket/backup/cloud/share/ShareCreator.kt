package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudErrors
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkRefused
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.ShareAddress
import com.markfoundry.sealedbucket.net.SigV4
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** What a link is made of: the chosen items (index entries, in the order chosen), how long it works, its tier, the viewer's origin ([com.markfoundry.sealedbucket.net.ShareAddress.viewer]) and an optional title. */
class ShareRequest(
    val items: List<CloudEntry>,
    val expiry: ShareExpiry,
    val tier: ShareTier,
    val viewer: String,
    val title: String? = null,
    /** The owner's tap for mobile data (as the library asks it); without it, a link is not made on mobile data. */
    val allowMetered: Boolean = false,
)

/**
 * What tier 1 presigns with: the destination's signing key, region and address as the gateway sends a request (`host` is
 * [com.markfoundry.sealedbucket.net.BucketPolicy.hostHeader], [prefix] the folder prefix). [toString] says nothing.
 */
@SealedBucketInternal
class ShareSigning(val credentials: BucketCredentials, val region: String, val host: String, val bucket: String, val prefix: String) {
    override fun toString(): String = "ShareSigning(hidden)"
}

/** What a session of the destination makes links with besides its reader: the manifest's writer and the bucket's signing facts. [toString] says nothing. */
@SealedBucketInternal
class ShareTools(val writer: ShareWriter, val signing: ShareSigning) {
    override fun toString(): String = "ShareTools(hidden)"
}

/** The one write a link makes: the manifest's `PUT` (the app gives the destination's own client, `S3Client.put`). */
@SealedBucketInternal
fun interface ShareWriter {
    @Throws(IOException::class)
    fun put(name: String, bytes: ByteArray)
}

/**
 * Why a link was not made, in the library's words ([OpenWhy]): the bucket refused ([refused]), could not be reached, answered ranged reads wrongly, the
 * phone is offline or on mobile data without the tap, a stop ([OpenWhy.CLOSED]), or some items cannot be shared: [missing] (not in the bucket) and [damaged]
 * (not an original of ours, or not the length the list says), by id.
 */
class ShareFailed(val why: OpenWhy, val refused: CloudWhy? = null, val missing: List<String> = emptyList(), val damaged: List<String> = emptyList()) : IOException("the link was not made: $why")

/**
 * The share service did not take a tier 2 link ([id]; its `S` is wiped). Offer a tier 1 link instead ([ShareCreator.fallBack]), never silently. It keeps the
 * items' header salts and the destination's [stamp] (no key: a salt is in every object's header), so the fallback reads no header again.
 */
class ShareRegistrationFailed internal constructor(
    val id: ShareId,
    cause: Throwable,
    internal val salts: Map<String, ItemHeaders.Salts> = emptyMap(),
    internal val stamp: String? = null,
) : IOException("the share service did not take the link", cause)

/** A link that was made: its [link], the [record] for the list, and the exact moment it stops working ([endMs], 0: never) for the sheet's line. */
class ShareCreated(val link: ShareLink, val record: ShareRecord, val endMs: Long)

/**
 * Makes a link (spec/WEB_SHARING.md sections 3, 4 and 7): checks the repository once a session, reads the items' header salts ([ShareHeaders], six at a
 * time), derives `K_o` and `K_t`, (tier 1) presigns `s/<shareId>`, `o/<id>` and `t/<id>` for the one same moment, builds and seals the manifest with a fresh
 * `S`, `PUT`s `s/<shareId>`, and (tier 2) registers the share. Blocking: off the main thread. A [stop] (or a closed session) ends it cleanly at the next
 * step, as [ShareFailed] of [OpenWhy.CLOSED]: before the `PUT` nothing is written; after it, at worst a stray `s/` object that no link names; a stop after
 * the registration cancels it again (best effort). A tier 1 link makes no request to anyone but the bucket.
 */
@SealedBucketInternal
class ShareCreator(
    private val reader: CloudReader,
    private val writer: ShareWriter,
    private val signing: ShareSigning,
    /** The share service, for tier 2 (null: only tier 1). */
    private val registrar: ShareRegistrar?,
    /** The clock links are signed and dated with (the gateway's, which a bucket's own time corrects). */
    private val now: () -> Long,
    private val rng: (Int) -> ByteArray,
    private val log: CoreLog = CoreLog.None,
) {
    /** [progress] is told how many of the items' headers are read so far, of how many (500 items are up to 1,000 reads), from the reading threads. */
    fun create(request: ShareRequest, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): ShareCreated =
        run(request, progress, stop, emptyMap())

    /** [create], with the salts already [known] of some items (a failed registration's): only the others' headers are read. */
    private fun run(request: ShareRequest, progress: (done: Int, total: Int) -> Unit, stop: () -> Boolean, known: Map<String, ItemHeaders.Salts>): ShareCreated {
        val items = checked(request)
        val stopped = { stop() || reader.closed }
        reader.gate(request.allowMetered)?.let { throw ShareFailed(it) }
        reader.checkRefusal()?.let { (why, refused) -> throw ShareFailed(why, refused) }
        val toRead = items.filter { it.id !in known }
        val reused = items.size - toRead.size
        val salts: Map<String, ItemHeaders> = try {
            if (toRead.isEmpty()) {
                progress(items.size, items.size)
                known
            } else {
                known + ShareHeaders.read(reader.newReads(stopped), toRead, done = { progress(reused + it, items.size) }, stop = stopped)
            }
        } catch (e: IOException) {
            throw failure(e)
        }
        val missing = items.filter { salts[it.id] === ItemHeaders.Missing }.map { it.id }
        val damaged = items.filter { salts[it.id] === ItemHeaders.Damaged }.map { it.id }
        if (missing.isNotEmpty() || damaged.isNotEmpty()) throw ShareFailed(if (missing.isNotEmpty()) OpenWhy.MISSING else OpenWhy.DAMAGED, missing = missing, damaged = damaged)
        if (stopped()) throw ShareFailed(OpenWhy.CLOSED)
        val id = ShareId.random(rng)
        // Wiped when this ends, made or not: the link and the record keep their own copies.
        val s = rng(ShareSeal.S_BYTES).also { require(it.size == ShareSeal.S_BYTES) }
        try {
            return make(request, items, salts, id, s, stopped)
        } catch (e: ShareRegistrationFailed) {
            throw e
        } catch (e: IOException) {
            // A session closed under the keys, a PUT that failed: in the library's words.
            throw failure(e)
        } finally {
            s.fill(0)
        }
    }

    /**
     * The tier 1 link offered after [failed] (spec/WEB_SHARING.md section 7): a **new** share id and `S` (the failed `S` was wiped), and a best-effort cancel
     * of the failed id, since a registration whose answer was lost may have been made. [request] must be tier 1.
     *
     * The cancel is sent at once on a thread of its own, and the link is made meanwhile: a service that just failed may not answer, and neither the link
     * nor a [stop] waits on it. Once the link is made, the cancel is given at most [CANCEL_WAIT_MS] more (a stop ends that wait); its answer never changes
     * the outcome. The failed run's header salts are used again when it was for this destination: only the items it did not read are read.
     */
    fun fallBack(failed: ShareRegistrationFailed, request: ShareRequest, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): ShareCreated {
        require(request.tier == ShareTier.PRESIGNED)
        val cancel = registrar?.let { service -> Thread({ cancelQuietly(service, failed.id) }, "share-cancel").apply { isDaemon = true }.also { it.start() } }
        if (stop()) throw ShareFailed(OpenWhy.CLOSED)
        val made = run(request, progress, stop, if (failed.stamp == reader.stamp) failed.salts else emptyMap())
        if (cancel != null) {
            val until = System.nanoTime() + CANCEL_WAIT_MS * 1_000_000
            while (cancel.isAlive && !stop() && System.nanoTime() < until) cancel.join(50)
        }
        return made
    }

    private fun cancelQuietly(service: ShareRegistrar, id: ShareId) {
        try {
            service.cancel(id)
        } catch (e: Exception) {
            // On a thread of its own: nothing it throws may end the app.
            log.w(TAG, "fallBack: the failed share could not be cancelled, ${e.javaClass.simpleName}")
        }
    }

    /**
     * The chosen items, once, after every check of what was asked: all of them run before any request, so a link is never half made (written, or
     * registered) for a reason the sheet could have known. An [IllegalArgumentException] is a sheet's bug, never the owner's.
     */
    private fun checked(request: ShareRequest): List<CloudEntry> {
        val items = request.items.distinctBy { it.id }
        require(items.size in 1..ShareManifest.MAX_ITEMS) { "1 to 500 items" }
        require(request.expiry.allows(request.tier)) { "that time is not for this tier" }
        require(request.tier == ShareTier.PRESIGNED || registrar != null) { "no share service" }
        require(ShareAddress.viewer(request.viewer) == request.viewer) { "the viewer's address is not in its checked form" }
        require(request.title == null || request.title.length <= ShareManifest.MAX_TITLE) { "the title is too long" }
        require(request.tier == ShareTier.SERVICE || signsObjects()) { "the bucket's signing facts make no address of an object" }
        return items
    }

    /** Whether [signing] presigns an address of an object of this bucket (a folder prefix without its slash, or a host that is not one, would not). */
    private fun signsObjects(): Boolean = try {
        ShareAddress.isObjectUrl(presigned(PROBE, STAMP.format(Instant.EPOCH), 1), PROBE)
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun presigned(name: String, amzDate: String, life: Long): String =
        SigV4.presign(signing.credentials, signing.region, signing.host, signing.bucket, signing.prefix + name, amzDate, life).url

    private fun make(request: ShareRequest, items: List<CloudEntry>, salts: Map<String, ItemHeaders>, id: ShareId, s: ByteArray, stopped: () -> Boolean): ShareCreated {
        // One moment for every address and for the manifest's own times, to the second (a signature's date has no milliseconds).
        val at = ShareExpiry.second(now())
        val endMs = request.expiry.endMs(at)
        val life = (request.expiry.durationMs ?: 0L) / 1000
        val amzDate = STAMP.format(Instant.ofEpochMilli(at))
        fun url(name: String) = presigned(name, amzDate, life)
        val presigned = request.tier == ShareTier.PRESIGNED
        val manifest = reader.withKeys { keys -> manifest(items, salts, keys, at, endMs, request.title, if (presigned) ::url else null) }
        val sealed = ShareSeal.sealManifest(s, id, manifest)
        if (stopped()) throw ShareFailed(OpenWhy.CLOSED)
        writer.put(id.objectName, sealed)
        // From here a stop leaves a stray s/ object: never read, never named by a link that was shown.
        if (stopped()) throw ShareFailed(OpenWhy.CLOSED)
        val link = if (presigned) ShareLink.presigned(request.viewer, s, id, url(id.objectName)) else register(request.viewer, s, id, endMs, items, salts, stopped)
        val photos = items.count { !it.mime.startsWith("video/") }
        val record = ShareRecord(id, s, request.tier, at, endMs, photos, items.size - photos, link.text, registrar?.host?.takeIf { !presigned })
        log.i(TAG, "create: tier ${request.tier.number}, ${items.size} items")
        return ShareCreated(link, record, endMs)
    }

    private fun register(viewer: String, s: ByteArray, id: ShareId, endMs: Long, items: List<CloudEntry>, salts: Map<String, ItemHeaders>, stopped: () -> Boolean): ShareLink {
        val service = registrar!!
        val keys = listOf(id.objectName) + items.flatMap { e -> listOfNotNull("o/${e.id}", "t/${e.id}".takeIf { (salts[e.id] as ItemHeaders.Salts).thumb != null }) }
        try {
            service.register(id, endMs, keys)
        } catch (e: IOException) {
            s.fill(0)
            throw ShareRegistrationFailed(id, e, items.associate { it.id to salts[it.id] as ItemHeaders.Salts }, reader.stamp)
        }
        if (stopped()) {
            try {
                service.cancel(id)
            } catch (e: IOException) {
                log.w(TAG, "register: a share made under a stop could not be cancelled, ${e.javaClass.simpleName}")
            }
            throw ShareFailed(OpenWhy.CLOSED)
        }
        return ShareLink.service(viewer, s, id)
    }

    /** The manifest of [items]: what the viewer shows of each (never its folder) and its keys, made inside the session's key lock and wiped once sealed. */
    private fun manifest(items: List<CloudEntry>, salts: Map<String, ItemHeaders>, keys: CloudKeys, at: Long, endMs: Long, title: String?, url: ((String) -> String)?): ShareManifest {
        val list = ArrayList<ShareManifest.Item>(items.size)
        try {
            for (e in items) {
                val k = ShareHeaders.keys(keys, CloudKeys.fromHex(e.id)!!, salts[e.id] as ItemHeaders.Salts)
                val urls = try {
                    url?.let { ShareManifest.Urls(it("o/${e.id}"), k.thumb?.let { _ -> it("t/${e.id}") }) }
                } catch (x: Throwable) {
                    k.wipe()
                    throw x
                }
                list += ShareManifest.Item(e.id, e.name, e.mime, e.size, e.width, e.height, e.takenMs, k.original, k.thumb, urls)
            }
        } catch (x: Throwable) {
            // Made part way (a session closed under the keys): the keys made so far go with it.
            ShareManifest(at, endMs, title, list).wipe()
            throw x
        }
        return ShareManifest(at, endMs, title, list)
    }

    private fun failure(e: IOException): ShareFailed = when (e) {
        is ShareFailed -> e
        is ChunkRefused -> ShareFailed(e.why, e.refused)
        // The writer's errors come straight from its client: classified as a reader's are (a refused key, the consent, the clock).
        else -> CloudReader.reasonOf(CloudErrors.classify(e), reader.closed).let { (why, refused) -> ShareFailed(why, refused) }
    }

    companion object {
        /** How long a made fallback link waits, at most, for the cancel of the failed one. */
        const val CANCEL_WAIT_MS = 2_000L

        private const val TAG = "ShareCreator"

        /** A manifest's name that no link has, to try the signing facts with. */
        private val PROBE = ShareId.PREFIX + "0".repeat(2 * ShareId.BYTES)
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    }
}

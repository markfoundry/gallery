package com.markfoundry.sealedbucket.backup.cloud.share

/** Where a link stands now: [LIVE], [ENDED] (its end has passed on the phone's clock), or [CANCELLED] (tier 2, by the owner). */
enum class ShareState { LIVE, ENDED, CANCELLED }

/**
 * One link as the phone keeps it in its sealed list (docs/WEB_SHARING.md section 7): the **whole link text** (Copy gives back exactly the link that was
 * made, whatever the viewer address is now), its id, `S`, tier, the service's host (tier 2), when it was made and ends (0: never), how many photos and
 * videos it holds, and whether it was cancelled. **Never a file name.** [toString] says nothing.
 */
class ShareRecord(
    val id: ShareId,
    s: ByteArray,
    val tier: ShareTier,
    val createdMs: Long,
    val endMs: Long,
    val photos: Int,
    val videos: Int,
    val link: String,
    val serviceHost: String?,
    val cancelled: Boolean = false,
) {
    private val s: ByteArray = s.copyOf().also { require(it.size == ShareSeal.S_BYTES) }

    init {
        require(endMs >= 0 && photos >= 0 && videos >= 0 && (serviceHost != null) == (tier == ShareTier.SERVICE))
    }

    /** A copy of the link's `S`. */
    fun s(): ByteArray = s.copyOf()

    fun state(nowMs: Long): ShareState = when {
        cancelled -> ShareState.CANCELLED
        endMs != 0L && nowMs >= endMs -> ShareState.ENDED
        else -> ShareState.LIVE
    }

    internal fun asCancelled(): ShareRecord = ShareRecord(id, s, tier, createdMs, endMs, photos, videos, link, serviceHost, cancelled = true)

    override fun toString(): String = "ShareRecord(tier ${tier.number}, hidden)"
}

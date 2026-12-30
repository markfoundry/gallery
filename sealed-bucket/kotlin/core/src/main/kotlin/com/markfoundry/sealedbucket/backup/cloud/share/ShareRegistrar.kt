package com.markfoundry.sealedbucket.backup.cloud.share

import java.io.IOException

/**
 * The owner's share service as the phone uses it (spec/WEB_SHARING.md section 6, the owner calls): the app's implementation goes through a gateway of its
 * own in `net/` with the owner's consent; the tests use a fake. Blocking; an [IOException] when the service did not take the call.
 */
interface ShareRegistrar {
    /** The service's host, kept with every tier 2 link it registered. */
    val host: String

    /**
     * `PUT /api/owner/shares/{id}`: the share ends at [expMs] (0: never) on the service's clock. [keys] are relative to the folder prefix, `s/<id>` first,
     * then `o/<id>` and `t/<id>` of each item: at most [MAX_KEYS].
     */
    @Throws(IOException::class)
    fun register(id: ShareId, expMs: Long, keys: List<String>)

    /** `DELETE /api/owner/shares/{id}`: at once, and again is fine. */
    @Throws(IOException::class)
    fun cancel(id: ShareId)

    /** `DELETE /api/owner/shares`: every share made before now (after a lost phone or a reset). */
    @Throws(IOException::class)
    fun cancelAll()

    companion object {
        /** The manifest and two objects for each of [ShareManifest.MAX_ITEMS] items. */
        const val MAX_KEYS = 1 + 2 * ShareManifest.MAX_ITEMS
    }
}

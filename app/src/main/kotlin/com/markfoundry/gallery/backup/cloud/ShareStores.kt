package com.markfoundry.gallery.backup.cloud

import android.content.Context
import com.markfoundry.gallery.AppInfo
import com.markfoundry.sealedbucket.backup.cloud.ShareLinks

/**
 * The share links of the destination set up now: the package's [ShareLinks] (the sealed list and site, sealed-bucket/spec/WEB_SHARING.md section 7) over the
 * phone's repository. The engine makes every request to the share service, over the network the repository was given ([CloudSession.transports]); the
 * app builds no gateway to it (`NetworkOnlyInNetTest`).
 */
object ShareStores {
    /** The `User-Agent` of every request to the share service: the engine sends its own fixed one, which the tests hold equal to this. */
    const val USER_AGENT = "${AppInfo.NAME}-share-links"

    /** The links of the destination set up now. Cheap to make; each of its calls reads the saved files: off the main thread. */
    fun links(context: Context): ShareLinks = CloudSession.phoneRepository(context).links()

    /** Stop using's count of the links made on this phone that still work: 0 without a list, null when it is there and cannot be read. Blocking. */
    fun liveLinks(context: Context, nowMs: Long = System.currentTimeMillis()): Int? = links(context).liveCount(nowMs)
}

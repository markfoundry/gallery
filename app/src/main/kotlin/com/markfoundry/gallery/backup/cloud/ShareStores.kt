package com.markfoundry.gallery.backup.cloud

import android.content.Context
import com.markfoundry.gallery.AppInfo
import com.markfoundry.sealedbucket.backup.cloud.ShareDoors
import com.markfoundry.sealedbucket.backup.cloud.ShareLinks
import com.markfoundry.sealedbucket.net.JdkTransport
import com.markfoundry.sealedbucket.net.ShareGateway
import com.markfoundry.sealedbucket.net.SharePolicy

/**
 * The share links of the destination set up now: the package's [ShareLinks] (the sealed list and site, sealed-bucket/spec/WEB_SHARING.md section 7) over the
 * phone's repository. **The one place in the app that builds a [ShareGateway]** ([doors]); `NetworkOnlyInNetTest` pins it.
 */
object ShareStores {
    /** The `User-Agent` of every request to the share service: the engine sends its own fixed one, which the tests hold equal to this. */
    const val USER_AGENT = "${AppInfo.NAME}-share-links"

    /**
     * The app's doors to the share service, used only while the format layer cannot be used (the engine has a gateway of its own over
     * the host's network): for each operation a new gateway with the saved site's own policy ([SharePolicy.forSite]: https, port 443,
     * exactly that host), the real transport, and the consent and the token [ShareLinks] reads from the sealed site for every request.
     */
    val doors = ShareDoors { host, consent, token -> SharePolicy.forSite(host)?.let { ShareGateway(it, JdkTransport(), consent, token, USER_AGENT) } }

    /** The links of the destination set up now. Cheap to make; each of its calls reads the saved files: off the main thread. */
    fun links(context: Context): ShareLinks = CloudSession.phoneRepository(context).links(doors)

    /** Stop using's count of the links made on this phone that still work: 0 without a list, null when it is there and cannot be read. Blocking. */
    fun liveLinks(context: Context, nowMs: Long = System.currentTimeMillis()): Int? = links(context).liveCount(nowMs)
}

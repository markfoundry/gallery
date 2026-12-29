package com.markfoundry.gallery.backup.cloud

import android.content.Context
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.backup.cloud.share.ShareList
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ShareGateway
import com.markfoundry.gallery.net.SharePolicy
import java.io.File

/**
 * The share links of the destination set up now: the package's [ShareLinks] (the sealed list and site, docs/WEB_SHARING.md section 7) over the
 * phone's repository. **The one place in the app that builds a [ShareGateway]** ([doors]); `NetworkOnlyInNetTest` pins it.
 */
object ShareStores {
    /** The `User-Agent` of every request to the share service: the same bytes as before the gateway left the app. */
    const val USER_AGENT = "${AppInfo.NAME}-share-links"

    /**
     * The app's doors to the share service: for each operation a new gateway with the saved site's own policy ([SharePolicy.forSite]: https, port
     * 443, exactly that host), the real transport, and the consent and the token [ShareLinks] reads from the sealed site for every request.
     */
    val doors = ShareDoors { host, consent, token -> host.let(SharePolicy::forSite)?.let { ShareGateway(it, JdkTransport(), consent, token, USER_AGENT) } }

    /** The links of the destination set up now. Cheap to make; each of its calls reads the saved files: off the main thread. */
    fun links(context: Context): ShareLinks = CloudSession.phoneRepository(context).links(doors)

    /** Stop using's count of the links made on this phone that still work: 0 without a list, null when it is there and cannot be read. Blocking. */
    fun liveLinks(context: Context, nowMs: Long = System.currentTimeMillis()): Int? = links(context).liveCount(nowMs)

    /** The list's file, for the cloud library's parts until they move into the package. */
    fun listFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, ShareList.FILE)
}

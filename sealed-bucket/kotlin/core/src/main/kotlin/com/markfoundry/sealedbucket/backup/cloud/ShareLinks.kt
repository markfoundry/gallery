package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSite
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSiteStore
import com.markfoundry.sealedbucket.net.ShareConsent
import com.markfoundry.sealedbucket.net.ShareDoor
import java.io.File
import java.io.IOException

/**
 * One new door per operation on the share service, so a stop ends only that operation's requests. Null: an address the host may not use.
 * Asking [consent] before every request and reading [token] for each one is the door's duty (the package cannot check it): withdrawing the
 * consent or removing the token must stop the very next request.
 */
fun interface ShareDoors {
    fun open(host: String, consent: ShareConsent, token: () -> String?): ShareDoor?
}

/**
 * The links this device made for one destination and its share site (spec/WEB_SHARING.md section 7), in [Host.keep] and stamped for the
 * destination, so they go with it: the sealed list ([RepoFiles.SHARES]) and the sealed site ([RepoFiles.SHARE_SITE], sealed by [Host.wrap]).
 * It **holds no key**: [list] makes the list's keys from the saved master key for one call and wipes them after. The bucket's consent is not
 * asked: the list is on this device, and cancelling a link needs only the share service. The destination is read at each call, and every
 * call reads the saved files: off the main thread.
 */
class ShareLinks internal constructor(
    private val host: Host,
    private val destination: () -> Destination?,
    private val load: () -> CloudSecrets.Saved?,
    private val doors: ShareDoors,
) {
    private val listFile = File(host.keep, RepoFiles.SHARES)
    private val sites = ShareSiteStore(File(host.keep, RepoFiles.SHARE_SITE), host.wrap)

    /** The site saved for the destination now, or null: none, another destination's, or the device key cannot open it. The caller wipes it. */
    fun site(): ShareSite? = destination()?.let { sites.load(it.targetId) }

    /** Saves [site] for the destination it names. */
    @Throws(IOException::class)
    fun saveSite(site: ShareSite) = sites.save(site)

    /**
     * [block] over the list of links, its keys made from the saved master key and wiped after, whatever [block] does. Null when there is no
     * destination or its key cannot be opened here: none saved, one kept for another place, or a master key of zeros.
     */
    fun <T> list(block: (ShareList) -> T): T? {
        val to = destination() ?: return null
        val saved = load() ?: return null
        val keys = try {
            // The list needs the master key only.
            saved.code.wipe()
            if (saved.targetId != to.targetId || !CloudRepo.usable(saved.master)) return null
            CloudKeys(saved.master)
        } finally {
            saved.master.fill(0) // CloudKeys holds its own copy
        }
        try {
            return block(ShareList(listFile, keys, keys.stamp(to.targetId)))
        } finally {
            keys.wipe()
        }
    }

    /** The links made here that still work at [nowMs], what Stop using counts first: 0 without a list, null when it is there and cannot be read. */
    fun liveCount(nowMs: Long): Int? = if (!listFile.isFile) 0 else list { it.liveCount(nowMs) }

    /**
     * A new registrar for one operation on the share service of the site saved now (ping, cancel, cancel all; its stop ends it for good), over
     * a door of its own. Null when there is no site, it has no token, or the host may not use its address. The consent and the token are read
     * from the sealed site again for every request: withdrawing consent, removing the token or changing the host stops the next one.
     */
    fun service(): ServiceRegistrar? {
        val targetId = destination()?.targetId ?: return null
        val saved = sites.load(targetId) ?: return null
        val at = try {
            saved.host.takeIf { saved.hasToken }
        } finally {
            saved.wipe()
        }
        val door = doors.open(at ?: return null, consentOf(targetId), tokenOf(targetId)) ?: return null
        return ServiceRegistrar(door, host.log)
    }

    /** Stop using, a new destination: the site and the list go with the destination, and need no key to go. The links keep working until they end. */
    fun forget() {
        sites.clear()
        listFile.delete()
        File(host.keep, "${RepoFiles.SHARES}.tmp").delete()
    }

    /** Whether the site saved now allows the service at the host a request is for: the sealed file is read for each request. */
    private fun consentOf(targetId: String) = ShareConsent { h ->
        sites.load(targetId)?.let { s ->
            try {
                s.consents(h)
            } finally {
                s.wipe()
            }
        } == true
    }

    /** The token saved now, read for each request. */
    private fun tokenOf(targetId: String): () -> String? = {
        sites.load(targetId)?.let { s ->
            try {
                s.tokenText()
            } finally {
                s.wipe()
            }
        }
    }
}

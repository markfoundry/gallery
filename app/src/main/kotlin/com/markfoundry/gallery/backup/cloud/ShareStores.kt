package com.markfoundry.gallery.backup.cloud

import android.content.Context
import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.cloud.share.ServiceRegistrar
import com.markfoundry.gallery.backup.cloud.share.ShareList
import com.markfoundry.gallery.backup.cloud.share.ShareSiteStore
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ShareGateway
import com.markfoundry.gallery.net.SharePolicy
import com.markfoundry.gallery.vault.android.KeystoreDeviceKey
import java.io.File

/**
 * The share links' files (docs/WEB_SHARING.md section 7), in the no-backup folder and stamped for the destination, so they go with it: the sealed share
 * site (`share-site.bin`) and the sealed list of links (`cloud-shares.json`). **The one place in the app that builds a [ShareGateway]**: with the saved
 * site's own policy ([SharePolicy.forSite]) and the real transport; `NetworkOnlyInNetTest` pins it.
 */
object ShareStores {
    fun site(context: Context): ShareSiteStore = ShareSiteStore(File(context.applicationContext.noBackupFilesDir, ShareSiteStore.FILE), KeystoreDeviceKey(CloudStores.KEY_ALIAS))

    fun listFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, ShareList.FILE)

    /** The destination set up now, as the share files are stamped: null without a bucket. Reads a store: off the main thread. */
    fun targetId(context: Context): String? {
        val c = CloudStores.config(context.applicationContext).flow.value
        return if (c.configured) BackupTargetIds.cloud(c.host, c.bucket, c.prefix) else null
    }

    /**
     * [block] with the list of links of the destination set up now, its keys made from the saved master key and wiped after. Null when there is no
     * destination or its secrets cannot be used ([CloudSession.cannotStart]). Blocking: off the main thread.
     */
    fun <T> withList(context: Context, block: (list: ShareList, targetId: String) -> T): T? {
        val app = context.applicationContext
        val config = CloudStores.config(app).flow.value
        val secrets = CloudStores.secrets(app).load()
        val usable = CloudSession.cannotStart(config, secrets) == null
        secrets?.code?.wipe()
        if (!usable || secrets == null) {
            secrets?.master?.fill(0)
            return null
        }
        val keys = CloudKeys(secrets.master)
        secrets.master.fill(0)
        try {
            val targetId = BackupTargetIds.cloud(config.host, config.bucket, config.prefix)
            return block(ShareList(listFile(app), keys, keys.stamp(targetId)), targetId)
        } finally {
            keys.wipe()
        }
    }

    /**
     * The share service of the site saved for [targetId], or null when there is none, no token, or an address the app may not use. The consent and the
     * token are read from the sealed file again for every request: withdrawing consent, removing the token or changing the host stops the next one. A
     * registrar is for one operation (its Stop ends it for good).
     */
    fun registrar(context: Context, targetId: String): ServiceRegistrar? {
        val store = site(context)
        val saved = store.load(targetId) ?: return null
        val host = saved.host
        val ready = saved.hasToken
        saved.wipe()
        if (!ready) return null
        val policy = SharePolicy.forSite(host) ?: return null
        val consent = { h: String -> store.load(targetId)?.let { s -> s.consents(h).also { s.wipe() } } == true }
        val token = { store.load(targetId)?.let { s -> s.tokenText().also { s.wipe() } } }
        return ServiceRegistrar(ShareGateway(policy, JdkTransport(), consent, token))
    }

    /** Stop using, a new destination: the site and the list of links are that destination's, and go with it. */
    fun forget(context: Context) {
        site(context).clear()
        val list = listFile(context)
        list.delete()
        File(list.parentFile, list.name + ".tmp").delete()
    }
}

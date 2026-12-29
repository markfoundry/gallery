package com.markfoundry.gallery.backup.cloud

import android.content.Context
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.cloud.share.ServiceRegistrar
import com.markfoundry.gallery.backup.cloud.share.ShareList
import com.markfoundry.gallery.backup.cloud.share.ShareSiteStore
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ShareConsent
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
    /** The `User-Agent` of every request to the share service: the same bytes as before the gateway left the app. */
    const val USER_AGENT = "${AppInfo.NAME}-share-links"

    fun site(context: Context): ShareSiteStore = ShareSiteStore(File(context.applicationContext.noBackupFilesDir, ShareSiteStore.FILE), KeystoreDeviceKey(CloudStores.KEY_ALIAS))

    fun listFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, ShareList.FILE)

    /** The destination set up now, as the share files are stamped: null without a bucket. Reads a store: off the main thread. */
    fun targetId(context: Context): String? {
        val c = CloudStores.config(context.applicationContext).flow.value
        return if (c.configured) BackupTargetIds.cloud(c.host, c.bucket, c.prefix) else null
    }

    /**
     * [block] with the list of links of the destination set up now, its keys made from the saved master key and wiped after. Null when there is no
     * destination or its key cannot be opened on this phone ([listable]). Blocking: off the main thread.
     */
    fun <T> withList(context: Context, block: (list: ShareList, targetId: String) -> T): T? {
        val app = context.applicationContext
        return withList(CloudStores.config(app).flow.value, CloudStores.secrets(app).load(), listFile(app), block)
    }

    /**
     * The list's keys can be made: a destination, its own secrets and a usable master key. The bucket's switch is not asked: the list is on this phone,
     * and cancelling a link needs only the share service (docs/WEB_SHARING.md section 7).
     */
    internal fun listable(config: CloudConfig, secrets: CloudSecrets.Saved?): Boolean =
        config.configured && secrets != null && secrets.targetId == BackupTargetIds.cloud(config.host, config.bucket, config.prefix) && CloudRepo.usable(secrets.master)

    /** [withList] over what was read: the secrets are wiped whatever happens. */
    internal fun <T> withList(config: CloudConfig, secrets: CloudSecrets.Saved?, file: File, block: (list: ShareList, targetId: String) -> T): T? {
        val usable = listable(config, secrets)
        secrets?.code?.wipe()
        if (!usable || secrets == null) {
            secrets?.master?.fill(0)
            return null
        }
        val keys = CloudKeys(secrets.master)
        secrets.master.fill(0)
        try {
            val targetId = BackupTargetIds.cloud(config.host, config.bucket, config.prefix)
            return block(ShareList(file, keys, keys.stamp(targetId)), targetId)
        } finally {
            keys.wipe()
        }
    }

    /** Stop using's count of the links made on this phone that still work: 0 without a list, null when it is there and cannot be read. Blocking. */
    fun liveLinks(context: Context, nowMs: Long = System.currentTimeMillis()): Int? {
        val app = context.applicationContext
        return liveLinks(CloudStores.config(app).flow.value, CloudStores.secrets(app).load(), listFile(app), nowMs)
    }

    internal fun liveLinks(config: CloudConfig, secrets: CloudSecrets.Saved?, file: File, nowMs: Long): Int? {
        if (!file.isFile) {
            secrets?.master?.fill(0)
            secrets?.code?.wipe()
            return 0
        }
        return withList(config, secrets, file) { list, _ -> list.liveCount(nowMs) }
    }

    /**
     * The share service of the site saved for [targetId], or null when there is none, no token, or an address the app may not use. The consent and the
     * token are read from the sealed file again for every request ([consentOf], [tokenOf]): withdrawing consent, removing the token or changing the host
     * stops the next one. A registrar is for one operation (its Stop ends it for good).
     */
    fun registrar(context: Context, targetId: String): ServiceRegistrar? =
        registrarOf(site(context), targetId, SharePolicy::forSite) { policy, consent, token -> ShareGateway(policy, JdkTransport(), consent, token, USER_AGENT) }

    /** [registrar] over [store]: [policyOf] the saved host, and [gateway] built with the per-request consent and token. */
    internal fun registrarOf(
        store: ShareSiteStore,
        targetId: String,
        policyOf: (String) -> SharePolicy?,
        gateway: (SharePolicy, ShareConsent, () -> String?) -> ShareGateway,
    ): ServiceRegistrar? {
        val saved = store.load(targetId) ?: return null
        val host = saved.host
        val ready = saved.hasToken
        saved.wipe()
        if (!ready) return null
        val policy = policyOf(host) ?: return null
        return ServiceRegistrar(gateway(policy, consentOf(store, targetId), tokenOf(store, targetId)), AppLog)
    }

    /** Whether the site saved now allows the service at the host asked: the sealed file is read for each request. */
    internal fun consentOf(store: ShareSiteStore, targetId: String): ShareConsent =
        ShareConsent { h -> store.load(targetId)?.let { s -> s.consents(h).also { s.wipe() } } == true }

    /** The token saved now, read for each request. */
    internal fun tokenOf(store: ShareSiteStore, targetId: String): () -> String? = { store.load(targetId)?.let { s -> s.tokenText().also { s.wipe() } } }

    /** Stop using, a new destination: the site and the list of links are that destination's, and go with it. */
    fun forget(context: Context) {
        site(context).clear()
        val list = listFile(context)
        list.delete()
        File(list.parentFile, list.name + ".tmp").delete()
    }
}

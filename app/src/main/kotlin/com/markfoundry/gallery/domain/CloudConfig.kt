package com.markfoundry.gallery.domain

import com.markfoundry.sealedbucket.backup.BackupTargetIds
import org.json.JSONObject

/**
 * The providers offered in the cloud form. A preset fills in what is typical (an example host, the region, path style): all of it
 * stays editable, and any S3-compatible service works under [CUSTOM]. Addresses are always path style (`host/bucket/key`), which
 * every one of them accepts. The hosts here are bare names, never web addresses.
 */
enum class CloudProvider(val label: String, val exampleHost: String, val exampleRegion: String, private val regionPattern: Regex?) {
    B2("Backblaze B2", "s3.us-west-004.backblazeb2.com", "us-west-004", Regex("""^s3\.([a-z0-9-]+)\.backblazeb2\.com$""")),
    R2("Cloudflare R2", "youraccountid.r2.cloudflarestorage.com", "auto", null),
    S3("Amazon S3", "s3.eu-central-1.amazonaws.com", "eu-central-1", Regex("""^s3[.-]([a-z0-9-]+)\.amazonaws\.com$""")),
    CUSTOM("Other", "", "us-east-1", null),
    ;

    /** The region a host name carries (`s3.us-west-004.backblazeb2.com`), or this preset's default when the host does not say. */
    fun regionFor(host: String): String = regionInHost(host) ?: exampleRegion

    /** The region this host name carries, or null when it carries none (`s3.amazonaws.com`, a host of another service, an empty field). */
    fun regionInHost(host: String): String? = regionPattern?.find(host.trim().lowercase())?.groupValues?.get(1)

    companion object {
        fun of(name: String?): CloudProvider = entries.firstOrNull { it.name == name } ?: B2
    }
}

/**
 * What Back up photos remembers for a cloud destination (`files/cloud.json`): where it is, and the consent the user gave. No key,
 * no secret and no code is here: those are in [com.markfoundry.sealedbucket.backup.cloud.CloudSecrets], sealed. [consentHost] and
 * [consentBucket] are the host and bucket the user allowed; a request to anything else is refused, and changing either asks again.
 */
data class CloudConfig(
    val provider: CloudProvider = CloudProvider.B2,
    val host: String = "",
    val region: String = "",
    val bucket: String = "",
    val prefix: String = "",
    val consentHost: String = "",
    val consentBucket: String = "",
    /** Only while the phone is charging (on by default; Wi-Fi is always required). */
    val chargingOnly: Boolean = true,
    /** At most how much the cloud library's saved copies take on this phone (1, 2, 5 or 10 GB); 0, or anything else: the default, 2 GB (`CachePolicy.capOrDefault`). */
    val savedCapBytes: Long = 0,
    /** "Back up automatically while charging on Wi-Fi" (on by default, also for a bucket set up before the switch existed): [com.markfoundry.gallery.backup.BackupAutoRule.cloudStart]. */
    val autoBackup: Boolean = true,
    /** "Skip files already backed up" (on by default): a file whose exact bytes the bucket holds is not uploaded again (sealed-bucket/spec/DEDUP.md). */
    val skipDuplicates: Boolean = true,
    /**
     * The user typed the recovery code (the last four characters, or all of it) back from their own copy, for this destination. Never the code or any part of it.
     * Off after every setup of a new repository, so the Back up page reminds until it is checked; on after an existing backup was opened by typing its whole code.
     */
    val codeConfirmed: Boolean = false,
    /**
     * "Back up new items on mobile data" (off by default, and off for every file saved before it existed). It counts only with [mobileConsentAtMs]:
     * [mobileAllowed].
     */
    val mobileData: Boolean = false,
    /** When the user allowed mobile data (epoch ms), or 0: only photos and videos added from then on go over it (`MobileData.isNew`). */
    val mobileConsentAtMs: Long = 0,
    /** At most how much goes over mobile data in a day (100 MB, 300 MB or 1 GB); 0, or anything else: the default, 300 MB (`MobileData.limitOrDefault`). */
    val mobileLimitBytes: Long = 0,
) {
    /** Mobile data is allowed for new items: the switch is on and the moment it was allowed is on record. */
    val mobileAllowed: Boolean get() = mobileData && mobileConsentAtMs > 0

    /** The user allowed mobile data at [nowMs] (the sheet's "Allow mobile data"), or turned it off again: off forgets the moment, so a later on starts from then. */
    fun withMobileData(on: Boolean, nowMs: Long): CloudConfig = if (on) copy(mobileData = true, mobileConsentAtMs = nowMs) else copy(mobileData = false, mobileConsentAtMs = 0)

    val configured: Boolean get() = host.isNotEmpty() && bucket.isNotEmpty() && region.isNotEmpty()

    /** The user allowed exactly this host and bucket. */
    fun consents(host: String, bucket: String): Boolean = host.isNotEmpty() && host == consentHost && bucket == consentBucket

    val allowed: Boolean get() = configured && consents(host, bucket)

    /** The page's name for the destination: `bucket on host`, and the folder when there is one. */
    val displayName: String get() = if (prefix.isEmpty()) "$bucket on $host" else "$bucket/${prefix.trimEnd('/')} on $host"

    /** The ledger id of the destination ([BackupTargetIds.cloud]): what a confirmation is for. */
    val target: String get() = BackupTargetIds.cloud(host, bucket, prefix)

    /** The code was checked for the destination [place] (as the page showed it): a config that is for another place by now takes nothing. */
    fun withCodeConfirmedFor(place: String): CloudConfig = if (target == place) copy(codeConfirmed = true) else this

    /**
     * This config, made by a setup, with the user's rules for this phone taken from [old]: "Only while charging", the saved copies' cap, "Skip files already backed up" and "Back up automatically".
     * [codeConfirmed] is not one of them: it is about the destination this config is for, so a new setup starts without it. Nor is the permission
     * for mobile data: it was given for the backup that was set up then, and a new destination asks again (the limit that was chosen is kept).
     */
    fun withRulesOf(old: CloudConfig): CloudConfig =
        copy(chargingOnly = old.chargingOnly, savedCapBytes = old.savedCapBytes, skipDuplicates = old.skipDuplicates, autoBackup = old.autoBackup).copy(mobileLimitBytes = old.mobileLimitBytes)

    fun withConsent(on: Boolean): CloudConfig = if (on) copy(consentHost = host, consentBucket = bucket) else copy(consentHost = "", consentBucket = "")

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("provider", provider.name)
        .put("host", host)
        .put("region", region)
        .put("bucket", bucket)
        .put("prefix", prefix)
        .put("consentHost", consentHost)
        .put("consentBucket", consentBucket)
        .put("chargingOnly", chargingOnly)
        .put("savedCapBytes", savedCapBytes)
        .put("skipDuplicates", skipDuplicates)
        .put("autoBackup", autoBackup)
        .put("codeConfirmed", codeConfirmed)
        .put("mobileData", mobileData)
        .put("mobileConsentAt", mobileConsentAtMs)
        .put("mobileLimitBytes", mobileLimitBytes)
        .toString()

    companion object {
        const val VERSION = 1

        fun fromJsonObject(o: JSONObject?): CloudConfig {
            if (o == null) return CloudConfig()
            return CloudConfig(
                provider = CloudProvider.of(o.optString("provider")),
                host = o.optString("host"),
                region = o.optString("region"),
                bucket = o.optString("bucket"),
                prefix = o.optString("prefix"),
                consentHost = o.optString("consentHost"),
                consentBucket = o.optString("consentBucket"),
                chargingOnly = o.optBoolean("chargingOnly", true),
                savedCapBytes = o.optLong("savedCapBytes", 0),
                skipDuplicates = o.optBoolean("skipDuplicates", true),
                autoBackup = o.optBoolean("autoBackup", true),
                codeConfirmed = o.optBoolean("codeConfirmed", false),
                mobileData = o.optBoolean("mobileData", false),
                mobileConsentAtMs = o.optLong("mobileConsentAt", 0),
                mobileLimitBytes = o.optLong("mobileLimitBytes", 0),
            )
        }
    }
}

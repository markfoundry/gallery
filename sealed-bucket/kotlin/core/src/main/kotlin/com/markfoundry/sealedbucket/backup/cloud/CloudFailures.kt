package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.TargetFull
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import com.markfoundry.sealedbucket.net.NetError
import java.io.IOException
import java.io.InterruptedIOException

/** Why a cloud destination cannot be used, as the page words it. */
enum class CloudWhy {
    /** The key id or application key is wrong, or it may not use this bucket. */
    WRONG_KEY,

    /** The bucket does not exist (for this key). */
    NO_BUCKET,

    /** The bucket cannot be reached: offline, timeouts, a server that keeps failing. */
    NO_CONNECTION,

    /** The user has not allowed (or withdrew) this host and bucket. */
    NOT_ALLOWED,

    /** The bucket is full or the account is over a limit. */
    FULL,

    /** The endpoint or region is wrong: a redirect, a refused address, a signature for another region. */
    WRONG_ENDPOINT,

    /** The bucket holds a backup this phone's recovery code does not open, the key object does not open to this phone's master key, or the backup's marker is gone. */
    WRONG_CODE,

    /** The bucket's repository was made by a newer version of the app than this one: nothing is read or written. */
    NEWER_FORMAT,

    /** The key saved for this bucket cannot be opened on this phone (a reset or restored phone): no request was made, and the key is not what a bucket refused. */
    NO_SECRETS,

    /** The saved folder name has one of the backup's own names (`o`, `t`, `x`, `k`, `s`, `repo.json`) as a part: an older build allowed it, and a repository there would share objects with the one above it. */
    BAD_FOLDER,

    /** The phone's clock is off: the bucket refuses a signature made with it, and told the right time too late to use, or the secure connection fails on the dates of the bucket's certificate. */
    CLOCK,

    /** The key object in the folder is not one this app wrote (it is far larger than a key object can be): nothing is read or changed. */
    BAD_REPOSITORY,

    /**
     * A write used all its tries and every answer carried an ETag that is not the MD5 of what was sent, never the same one twice, while the object the provider holds is the right
     * size: the provider's ETag cannot be told from a damaged copy, so the run ends instead of failing every file of the library the same way.
     */
    UNVERIFIABLE_ETAG,

    /**
     * The format layer cannot be used in this process (a build without it, a library that did not load or failed its self-test): nothing was sent,
     * and the saved key and recovery code are kept. Never "no key" or "wrong code"; a restart tries the library again.
     */
    FORMAT_UNAVAILABLE,
}

/** A [TargetUnavailable] or [TargetFull] that says why: the run ends, and the page names it. */
@SealedBucketInternal
interface CloudFailure {
    val why: CloudWhy
}

@SealedBucketInternal
class CloudUnavailable(override val why: CloudWhy, cause: Throwable? = null) : TargetUnavailable("the cloud destination cannot be used: $why", cause), CloudFailure

@SealedBucketInternal
class CloudFull(cause: Throwable? = null) : TargetFull("the bucket is full or over a limit", cause), CloudFailure {
    override val why: CloudWhy get() = CloudWhy.FULL
}

/** Turns what a bucket or the network said into the failure classes the engine knows. Pure, so every mapping is tested. */
@SealedBucketInternal
object CloudErrors {
    private val KEY_CODES = setOf("InvalidAccessKeyId", "SignatureDoesNotMatch", "AccessDenied", "InvalidToken", "ExpiredToken", "InvalidSecurity", "Unauthorized", "unauthorized", "bad_auth_token")
    private val ENDPOINT_CODES = setOf("AuthorizationHeaderMalformed", "PermanentRedirect", "InvalidRegionName", "IllegalLocationConstraintException", "AuthorizationQueryParametersError")
    private val FULL_CODES = setOf("QuotaExceeded", "StorageLimitExceeded", "UsageCapExceeded", "cap_exceeded", "InsufficientStorage", "MaxStorageExceeded")

    /** [e] as an exception of the engine's kind: a run-ending [CloudUnavailable] or [CloudFull], or [e] itself (this one file failed, or a stop). */
    fun classify(e: IOException): IOException {
        if (e is InterruptedIOException || e is CloudFailure) return e
        return when (e) {
            is S3Error -> fromS3(e)
            is NetError.ConsentRequired -> CloudUnavailable(CloudWhy.NOT_ALLOWED, e)
            // The secure connection fails on a certificate's dates, which a clock that is days out does: not a connection that could be tried again.
            is NetError.CertificateDates -> CloudUnavailable(CloudWhy.CLOCK, e)
            is NetError.HttpStatus -> if (e.code in 300..399) CloudUnavailable(CloudWhy.WRONG_ENDPOINT, e) else e
            is NetError.HostNotAllowed, is NetError.InsecureUrl, is NetError.BadUrl, is NetError.BadRequestHeader -> CloudUnavailable(CloudWhy.WRONG_ENDPOINT, e)
            else -> e
        }
    }

    private fun fromS3(e: S3Error): IOException {
        val code = e.code
        if (e.status == 507 || code in FULL_CODES || (e.status == 403 && looksFull(e.detail))) return CloudFull(e)
        if (e.status == 404 && code == "NoSuchBucket") return CloudUnavailable(CloudWhy.NO_BUCKET, e)
        if (code == "RequestTimeTooSkewed" || code == "RequestExpired") return CloudUnavailable(CloudWhy.CLOCK, e)
        if (code in ENDPOINT_CODES || e.status in 300..399) return CloudUnavailable(CloudWhy.WRONG_ENDPOINT, e)
        if (e.status == 401 || (e.status == 403 && (code == null || code in KEY_CODES))) return CloudUnavailable(CloudWhy.WRONG_KEY, e)
        return e
    }

    private fun looksFull(detail: String): Boolean {
        val d = detail.lowercase()
        return "cap exceeded" in d || "usage cap" in d || "quota" in d || "storage limit" in d || "not enough space" in d
    }

    /** A failure that a server or the network could clear up by itself: it counts toward "this bucket cannot be reached". */
    fun isTransient(e: IOException): Boolean = e is NetError.Unreachable || (e is S3Error && e.retryable) || (e is NetError && e.retryable)
}

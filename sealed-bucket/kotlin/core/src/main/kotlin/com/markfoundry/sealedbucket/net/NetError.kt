package com.markfoundry.sealedbucket.net

import java.io.IOException

/**
 * Why a model download could not even start or carry on, as a type the screens and the worker can act on. Thrown by the
 * gateway ([ModelGateway]) and by the transport; each one says whether trying again later can help ([retryable]).
 * Two errors are equal when they are the same kind with the same message, so tests can compare them.
 */
sealed class NetError(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** The switch for this model is off: no connection was opened. */
    class ConsentRequired(val modelId: String) : NetError("Downloads are not allowed for $modelId")

    /** The address is not a web address at all, or has a user name in it. */
    class BadUrl : NetError("The address is not valid")

    /** Anything but https. */
    class InsecureUrl(val scheme: String?) : NetError("Only https addresses are allowed (not ${scheme ?: "none"})")

    /** The host is not one of the sources in the catalogue (or a documented CDN host of one). */
    class HostNotAllowed(val host: String) : NetError("$host is not an allowed download source")

    class TooManyRedirects : NetError("The server redirected too many times")

    /** The server answered with something other than the file. */
    class HttpStatus(val code: Int) : NetError("The server answered $code")

    /** A request header value cannot be sent as it is (control or non-ASCII characters). Trying again cannot help. */
    class BadRequestHeader(val header: String) : NetError("The request header $header cannot be sent")

    /** The server's answer cannot be used ([what] is wrong with it). Trying again would get the same answer. */
    class BadAnswer(val what: String) : NetError("The server's answer cannot be used: $what")

    /** The connection failed or broke: offline, a timeout, a reset, a certificate that did not check out. */
    class Unreachable(cause: Throwable) : NetError("The connection failed: ${cause.message ?: cause.javaClass.simpleName}", cause)

    /**
     * The secure connection failed because the certificate is not valid **at the time the phone's clock says** (not yet valid, or expired): a phone whose
     * date is far off cannot talk to any bucket. Trying again cannot help until the clock is set, so it is not [retryable].
     */
    class CertificateDates(cause: Throwable) : NetError("The certificate is not valid at this phone's date", cause)

    /** Whether the same request can work later: a broken connection or a busy server, never a refusal or a missing file. */
    val retryable: Boolean
        get() = when (this) {
            is Unreachable -> true
            is HttpStatus -> code == 408 || code == 429 || code in 500..599
            else -> false
        }

    override fun equals(other: Any?): Boolean = other is NetError && other::class == this::class && other.message == message

    override fun hashCode(): Int = javaClass.hashCode() * 31 + (message?.hashCode() ?: 0)
}

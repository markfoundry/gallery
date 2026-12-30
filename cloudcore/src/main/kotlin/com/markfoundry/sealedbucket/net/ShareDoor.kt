package com.markfoundry.sealedbucket.net

/** The cloud core's only way to the owner's share service (docs/WEB_SHARING.md section 6): on the phone [ShareGateway], which asks for consent first. */
interface ShareDoor {
    val host: String

    /** The answer to [method] [path], with [body] (JSON) for a `PUT`. A 3xx is thrown; any other status is returned for the caller to read. */
    @Throws(NetError::class)
    fun send(method: String, path: String, body: ByteArray? = null): ShareAnswer

    /** Closes the connection that is open and refuses new ones (Stop, Back): a request that waits for a slow service ends at once. */
    fun cancel()

    companion object {
        /** The owner token as the service takes it: 256 random bits, base64url without padding (43 characters). */
        val TOKEN = Regex("[A-Za-z0-9_-]{43}")
    }
}

/** Whether the user allowed the share service at [host]. Asked before every request, so withdrawing consent stops the very next one. */
fun interface ShareConsent {
    fun allows(host: String): Boolean
}

/** What the share service answered: the status and the start of its body (the gateway keeps at most 4 KiB). Never logged. */
class ShareAnswer(val code: Int, val body: ByteArray)

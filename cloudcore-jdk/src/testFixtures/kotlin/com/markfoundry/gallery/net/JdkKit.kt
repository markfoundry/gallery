package com.markfoundry.gallery.net

import java.io.IOException
import java.io.InputStream

/**
 * What tests outside this module read of the transport that stays internal: the body stream of a bucket answer and what a failed request
 * becomes. Its users (the cloud errors and the bucket client's body tests) move into this module with the client; then this goes. Test
 * fixtures, so a release never holds them.
 */
object JdkKit {
    /** A bucket answer's body as the transport hands it over: every failure a broken connection, or a stop once [cancelled]. */
    fun bodyStream(input: InputStream, cancelled: () -> Boolean = { false }): InputStream = BodyStream(input, cancelled)

    /** What [transport] makes of a bucket request that failed with [e]. */
    fun failureOf(transport: JdkTransport, e: IOException): IOException = transport.failureOf(e)

    /** Whether [e] is a secure connection that failed on a certificate's dates. */
    fun certificateDatesWrong(e: IOException): Boolean = JdkTransport.certificateDatesWrong(e)
}

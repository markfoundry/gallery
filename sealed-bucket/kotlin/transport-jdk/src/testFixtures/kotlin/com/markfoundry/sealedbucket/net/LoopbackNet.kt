package com.markfoundry.sealedbucket.net

/**
 * The loopback network of the tests and the debug harnesses: the one way to a transport that allows cleartext and to policies for a local
 * server, which stay `internal` (out of the public API). Never in a release build; the app's `NetworkOnlyInNetTest` keeps it out of the app's
 * main code and allows it in one debug harness only.
 */
object LoopbackNet {
    /** A transport that also speaks plain http, for a fake server on this machine. */
    fun transport(): JdkTransport = JdkTransport(allowCleartext = true)

    /** Plain http to [host] on exactly [port], for the bucket [bucket]. */
    fun bucketPolicy(host: String, bucket: String, port: Int): BucketPolicy = BucketPolicy.forLocalTests(host, bucket, port)

    /** Plain http to [host] on exactly [port], owner paths only. */
    fun sharePolicy(host: String, port: Int): SharePolicy = SharePolicy.forLocalService(host, port)
}

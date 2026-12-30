package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.S3Client
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.util.concurrent.atomic.AtomicInteger

/**
 * A bucket that fails the test on any call: every request of a [reader] it makes (repo.json, `k`, a thumbnail, an original) counts in [calls] and
 * throws an [AssertionError] (not an IOException, which the code would take for "could not reach"). What such a session opens came from the phone.
 */
class NoBucket(private val rig: CloudRig) {
    val calls = AtomicInteger()

    private val transport = object : BucketTransport {
        override fun send(request: BucketRequest): HttpResponse {
            calls.incrementAndGet()
            throw AssertionError("the bucket was asked")
        }
    }

    /** A session of [rig]'s keys under [stamp], offline unless [link] says otherwise. */
    fun reader(stamp: String, link: () -> Link = { Link.NONE }): CloudReader {
        val policy = LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port)
        return CloudReader(
            makeClient = { stop, tries -> S3Client(BucketGateway(policy, transport, { _, _ -> true }, { rig.server.credentials }, rig.server.region), "", stop, sleep = {}, maxTries = tries) },
            keys = CloudKeys(rig.master), code = rig.code.copy(), stamp = stamp, targetId = rig.targetId, link = link,
        )
    }
}

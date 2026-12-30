package com.markfoundry.sealedbucket.backup.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** A destination printed (a host's log line, a message) says nothing of where the backup lives. */
class DestinationTest {
    @Test
    fun aPrintedDestinationNamesNoEndpointBucketFolderOrRegion() {
        val to = Destination("s3.example.com", "holiday-bucket", "phone/", "us-west-004")
        val printed = "$to"
        for (part in listOf("s3.example.com", "holiday-bucket", "phone", "us-west-004")) assertFalse("$part in $printed", printed.contains(part))
        assertEquals("still compared by its parts", Destination("s3.example.com", "holiday-bucket", "phone/", "us-west-004"), to)
    }
}

package com.markfoundry.sealedbucket.backup.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a phone already holds is found by these strings: each is written out here, never read from the constant it checks. */
class RepoFilesTest {
    @Test
    fun everyLocalNameIsTheStringAPhoneAlreadyHolds() {
        val names = listOf(
            RepoFiles.SECRETS to "cloud-secrets.bin",
            RepoFiles.JOURNAL to "cloud-index.journal",
            RepoFiles.STATE to "cloud-state.json",
            RepoFiles.LIBRARY to "cloud-library",
            RepoFiles.RESTORE_QUEUE to "cloud-restore.json",
            RepoFiles.RESTORE_STEPS to "cloud-restore.json.log",
            RepoFiles.SHARES to "cloud-shares.json",
            RepoFiles.SHARE_SITE to "share-site.bin",
            RepoFiles.THUMBS to "cloud-thumbs",
            RepoFiles.OPEN to "cloud-open",
            RepoFiles.MEDIA to "cloud-media",
            RepoFiles.DEVICE_KEY to "photos_cloud_device",
        )
        for ((actual, expected) in names) assertEquals(expected, actual)
        assertEquals("no two share a name", names.size, names.map { it.first }.toSet().size)
    }

    @Test
    fun theTargetIdIsTheLedgersStringAndTheRegionIsNotInIt() {
        assertEquals("cloud:s3.example.com/b/phone/", Destination("s3.example.com", "b", "phone/", "us-west-004").targetId)
        assertEquals("cloud:s3.example.com/b/", Destination("s3.example.com", "b", "", "auto").targetId)
        assertEquals(Destination("h.example.com", "b", "p/", "one").targetId, Destination("h.example.com", "b", "p/", "two").targetId)
    }
}

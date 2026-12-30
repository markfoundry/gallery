package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.sealedbucket.backup.cloud.restore.FakeRestorePhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The restore tests take the backup keys from [FakeRestorePhone.sources], which builds them without the app's library types. This holds
 * it to the app's own rule: the same rows, as the library gives them to [BackupSelection.sources] with every folder chosen, make exactly
 * the same sources, in the same order.
 */
class RestorePhoneSelectionTest {
    /** The rows as the library lists them (MediaStore's columns): Trash carries its expiry, the folder its last name. */
    private fun mediaItems(phone: FakeRestorePhone): List<MediaItem> = phone.items.values.map { i ->
        val r = i.row
        MediaItem(
            id = r.mediaId, isVideo = r.video, mime = i.mime, name = r.name, takenMs = r.takenMs, dateSource = DateSource.TAKEN, sizeBytes = r.sizeBytes,
            width = 0, height = 0, durationMs = 0, bucket = r.relativePath.trimEnd('/').substringAfterLast('/'), relativePath = r.relativePath, favorite = false,
            expiresSec = if (r.trashed) 1_800_000_000L else 0, modifiedSec = r.modifiedMs / 1000, untyped = r.untyped,
        )
    }

    @Test
    fun theFakePhoneTakesWhatTheAppsSelectionOfEveryFolderTakes() {
        val phone = FakeRestorePhone()
        phone.add("IMG_1.jpg", byteArrayOf(1))
        phone.add("IMG_1.jpg", byteArrayOf(2), folder = "DCIM/Camera/")
        phone.add("img_1.jpg", byteArrayOf(3), folder = "dcim/camera/")
        phone.add("VID_2.mp4", byteArrayOf(4), folder = "Movies/", mime = "video/mp4")
        phone.add("IMG_3.jpg", byteArrayOf(5), trashed = true)
        phone.add("IMG_4.jpg", byteArrayOf(6), takenMs = 0)
        phone.add("IMG_5.jpg", byteArrayOf(7), takenMs = 0, modifiedMs = 0)
        phone.add("IMG_6.jpg", byteArrayOf(8), folder = "")
        phone.add("IMG_7.jpg", byteArrayOf(9), id = -5)
        val untyped = phone.add("IMG_8.heic", byteArrayOf(10), folder = "Download/", mime = "image/heic")
        phone.item(untyped.mediaId).row = untyped.copy(untyped = true)
        val edited = phone.add("IMG_9.jpg", byteArrayOf(11), takenMs = 0)
        phone.edit(edited.mediaId, byteArrayOf(12, 13), modifiedMs = 1_700_000_123_456L)

        val all = mediaItems(phone)
        val app = BackupSelection.sources(all, all.mapTo(HashSet()) { Albums.keyOf(it) })
        val fake = phone.sources()
        assertEquals(app, fake)
        // Not two empty lists: the twins got their ids, Trash and the negative id stayed out, the edit kept whole seconds and its own date.
        assertEquals(9, fake.size)
        assertTrue(fake.map { it.key }.toString(), fake.count { it.key.startsWith("DCIM/Camera/IMG_1.jpg#") } == 2)
        assertEquals(1_700_000_123_000L, fake.single { it.mediaId == edited.mediaId }.dateMs)
        assertTrue(fake.single { it.mediaId == untyped.mediaId }.untyped)
    }
}

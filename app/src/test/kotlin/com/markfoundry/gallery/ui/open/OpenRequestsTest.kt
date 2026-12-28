package com.markfoundry.gallery.ui.open

import com.markfoundry.gallery.domain.FormatKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRequestsTest {
    private val view = "android.intent.action.VIEW"
    private val send = "android.intent.action.SEND"
    private val sendMany = "android.intent.action.SEND_MULTIPLE"

    @Test
    fun viewOpensItsDataWithTheIntentsType() {
        assertEquals(listOf(Incoming("content://x/1", "image/heic")), OpenRequests.items(view, "content://x/1", "image/heic", emptyList(), emptyList()))
        assertEquals(listOf(Incoming("file:///sdcard/a.mkv", null)), OpenRequests.items(view, "file:///sdcard/a.mkv", "video/*", emptyList(), emptyList()))
    }

    @Test
    fun sendOpensItsStreamsInOrderOnce() {
        val got = OpenRequests.items(sendMany, null, "image/*", listOf("content://a/1", "content://a/2", "content://a/1"), listOf("content://a/2", "content://a/3"))
        assertEquals(listOf("content://a/1", "content://a/2", "content://a/3"), got.map { it.uri })
        assertTrue(got.all { it.mime == null })
        assertEquals(listOf(Incoming("content://a/9", "video/mp4")), OpenRequests.items(send, null, "video/mp4", listOf("content://a/9"), emptyList()))
    }

    @Test
    fun onlyContentAndFileUrisAreOpened() {
        assertEquals(emptyList<Incoming>(), OpenRequests.items(view, "https://example.com/a.jpg", "image/jpeg", emptyList(), emptyList()))
        assertEquals(emptyList<Incoming>(), OpenRequests.items(view, null, "image/jpeg", emptyList(), emptyList()))
        assertEquals(emptyList<Incoming>(), OpenRequests.items("android.intent.action.EDIT", "content://x/1", "image/jpeg", emptyList(), emptyList()))
        assertEquals(1, OpenRequests.items(view, "CONTENT://x/1", null, emptyList(), emptyList()).size)
    }

    @Test
    fun libraryUrisAreKnownByTheirMediaStoreId() {
        assertEquals(42L, OpenRequests.mediaStoreId("content://media/external/images/media/42"))
        assertEquals(7L, OpenRequests.mediaStoreId("content://media/external_primary/video/media/7"))
        assertEquals(9L, OpenRequests.mediaStoreId("content://media/external/file/9"))
        assertEquals(12L, OpenRequests.mediaStoreId("content://com.android.providers.media.documents/document/image%3A12"))
        assertEquals(13L, OpenRequests.mediaStoreId("content://com.android.providers.media.documents/document/video:13"))
        // The photo picker and other apps' files are never library items, nor is audio, nor the app's own file provider (the Vault's files).
        assertNull(OpenRequests.mediaStoreId("content://media/picker/0/com.android.providers.media.photopicker/media/1000000035"))
        assertNull(OpenRequests.mediaStoreId("content://media/external/audio/media/4"))
        assertNull(OpenRequests.mediaStoreId("content://com.android.providers.media.documents/document/audio%3A4"))
        assertNull(OpenRequests.mediaStoreId("content://com.whatsapp.provider.media/item/1"))
        assertNull(OpenRequests.mediaStoreId("content://com.markfoundry.gallery.fileprovider/vault/42"))
        assertNull(OpenRequests.mediaStoreId("content://media/external/images/media/abc"))
        // The library reads the external volumes: a card's (a volume name) counts, the internal volume does not.
        assertEquals(5L, OpenRequests.mediaStoreId("content://media/0123-4567/images/media/5"))
        assertNull(OpenRequests.mediaStoreId("content://media/internal/images/media/5"))
        assertNull(OpenRequests.mediaStoreId("content://media/INTERNAL/video/media/5"))
        assertNull(OpenRequests.mediaStoreId("content://media/internal/file/5"))
        assertNull(OpenRequests.mediaStoreId("file:///sdcard/DCIM/a.jpg"))
    }

    @Test
    fun theMimeTypeIsTheFirstExactOne() {
        assertEquals("image/heic", OpenRequests.mime("image/heic", "image/jpeg", "a.png", "image/png"))
        assertEquals("image/jpeg", OpenRequests.mime("image/*", "image/jpeg", "a.png", null))
        assertEquals("image/png", OpenRequests.mime("*/*", "application/octet-stream", "a.png", "image/gif"))
        assertEquals("image/gif", OpenRequests.mime(null, null, "download", "image/gif"))
        assertEquals("audio/mpeg", OpenRequests.mime("audio/*", null, "song.mp3", null))
        assertNull(OpenRequests.mime("*/*", null, null, null))
    }

    @Test
    fun thePickerListsWhatTheCallerAsksFor() {
        assertEquals(setOf(FormatKind.IMAGE), OpenRequests.pickKinds("image/*", emptyList()))
        assertEquals(setOf(FormatKind.VIDEO), OpenRequests.pickKinds("video/mp4", emptyList()))
        assertEquals(setOf(FormatKind.IMAGE, FormatKind.VIDEO), OpenRequests.pickKinds("*/*", listOf("image/*", "video/*")))
        assertEquals(setOf(FormatKind.IMAGE, FormatKind.VIDEO), OpenRequests.pickKinds("*/*", emptyList()))
        assertEquals(setOf(FormatKind.IMAGE), OpenRequests.pickKinds("vnd.android.cursor.dir/image", emptyList()))
        assertEquals(setOf(FormatKind.VIDEO), OpenRequests.pickKinds(null, listOf("video/mp4", "application/pdf")))
        assertEquals(setOf(FormatKind.IMAGE, FormatKind.VIDEO), OpenRequests.pickKinds(null, emptyList()))
    }

    @Test
    fun aPickerAskedForOneMimeTypeListsOnlyThat() {
        assertTrue(OpenRequests.accepts("image/png", "image/png", emptyList()))
        assertTrue(!OpenRequests.accepts("image/jpeg", "image/png", emptyList()))
        assertTrue(OpenRequests.accepts("image/jpeg", "image/*", emptyList()))
        assertTrue(OpenRequests.accepts("video/mp4", "*/*", listOf("image/*", "video/mp4")))
        assertTrue(!OpenRequests.accepts("video/webm", "*/*", listOf("image/*", "video/mp4")))
        assertTrue(OpenRequests.accepts("video/webm", null, emptyList()))
    }

    @Test
    fun thePickerSaysWhatToChoose() {
        assertEquals("Choose a photo", OpenRequests.pickTitle(setOf(FormatKind.IMAGE), multiple = false))
        assertEquals("Choose videos", OpenRequests.pickTitle(setOf(FormatKind.VIDEO), multiple = true))
        assertEquals("Choose a photo or video", OpenRequests.pickTitle(setOf(FormatKind.IMAGE, FormatKind.VIDEO), multiple = false))
        assertEquals("Choose photos and videos", OpenRequests.pickTitle(setOf(FormatKind.IMAGE, FormatKind.VIDEO), multiple = true))
    }
}

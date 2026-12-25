package com.markfoundry.gallery.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalUrisTest {
    @Test
    fun onlyFilesAndTheMediaProviderAreLocal() {
        for (s in listOf(null, "file", "content")) assertTrue("$s", LocalUris.isLocal(s))
    }

    @Test
    fun everythingTheNetworkCouldAnswerIsNot() {
        for (s in listOf("http", "https", "HTTP", "Https", "FILE", "Content", "ftp", "rtsp", "rtmp", "udp", "data", "android.resource", "vault", "", " file", "file ")) {
            assertFalse("\"$s\"", LocalUris.isLocal(s))
        }
    }
}

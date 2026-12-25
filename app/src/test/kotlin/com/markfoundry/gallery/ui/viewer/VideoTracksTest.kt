package com.markfoundry.gallery.ui.viewer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTracksTest {
    @Test
    fun aVideoTrackNoDecoderTakesIsUnplayable() {
        assertTrue(VideoTracks.unplayable(hasVideoTrack = true, videoSupported = false))
        assertFalse(VideoTracks.unplayable(hasVideoTrack = true, videoSupported = true))
        // Sound only: it plays, over the poster.
        assertFalse(VideoTracks.unplayable(hasVideoTrack = false, videoSupported = false))
    }
}

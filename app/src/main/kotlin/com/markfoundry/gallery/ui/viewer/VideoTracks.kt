package com.markfoundry.gallery.ui.viewer

/** When a video cannot be played here, and what the page then says (VideoPage's error state). */
internal object VideoTracks {
    const val ERROR = "This video can't be played here"

    /**
     * The file has a video track and no decoder on this phone takes any of its video tracks (media3's
     * `Tracks.isTypeSupported(VIDEO, allowExceedsCapabilities = true)`): playing would give sound over a still poster.
     * A file with no video track at all (sound only) is not "unplayable".
     */
    fun unplayable(hasVideoTrack: Boolean, videoSupported: Boolean): Boolean = hasVideoTrack && !videoSupported
}

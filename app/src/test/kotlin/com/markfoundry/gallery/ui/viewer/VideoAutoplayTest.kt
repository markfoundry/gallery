package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.settings.VideoAutoplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoAutoplayTest {
    private val plain = AutoplayEnv(touchExploration = false, reducedMotion = false)
    private val talkBack = AutoplayEnv(touchExploration = true, reducedMotion = false)
    private val reduced = AutoplayEnv(touchExploration = false, reducedMotion = true)

    /** A video settling (a photo, null, is the one case with no start). */
    private fun AutoplaySession.settle(id: Long, mode: VideoAutoplay, env: AutoplayEnv): AutoplayStart = onSettled(id, mode, env)!!

    @Test
    fun eachChoiceStartsAsItSays() {
        val s = AutoplaySession()
        assertEquals(AutoplayStart(play = false, muted = false, fromMs = 0), s.settle(1, VideoAutoplay.OFF, plain))
        assertEquals(AutoplayStart(play = true, muted = true, fromMs = 0), s.settle(2, VideoAutoplay.MUTED, plain))
        assertEquals(AutoplayStart(play = true, muted = false, fromMs = 0), s.settle(3, VideoAutoplay.WITH_SOUND, plain))
    }

    @Test
    fun mutedWaitsForATapWithTalkBackOrReducedMotionAndThenPlaysWithSound() {
        val s = AutoplaySession()
        // A TalkBack user presses Play and hears the video; a moving video is motion when animations are reduced.
        assertEquals(AutoplayStart(play = false, muted = false, fromMs = 0), s.settle(1, VideoAutoplay.MUTED, talkBack))
        assertEquals(AutoplayStart(play = false, muted = false, fromMs = 0), s.settle(2, VideoAutoplay.MUTED, reduced))
        // With sound and Off are explicit: they hold either way.
        assertTrue(s.settle(3, VideoAutoplay.WITH_SOUND, talkBack).play)
        assertTrue(s.settle(4, VideoAutoplay.WITH_SOUND, reduced).play)
        assertFalse(s.settle(5, VideoAutoplay.OFF, plain).play)
    }

    @Test
    fun unmutingLastsForTheSessionOnly() {
        val s = AutoplaySession()
        assertTrue(s.settle(1, VideoAutoplay.MUTED, plain).muted)
        s.onUserMute(muted = false)
        // The next video in this viewer keeps the sound on, and still starts by itself.
        assertEquals(AutoplayStart(play = true, muted = false, fromMs = 0), s.settle(2, VideoAutoplay.MUTED, plain))
        // Muting again holds too, even under With sound.
        s.onUserMute(muted = true)
        assertTrue(s.settle(3, VideoAutoplay.WITH_SOUND, plain).muted)
        // A new viewer session starts from the setting again.
        assertTrue(AutoplaySession().settle(4, VideoAutoplay.MUTED, plain).muted)
        assertFalse(AutoplaySession().settle(4, VideoAutoplay.WITH_SOUND, plain).muted)
    }

    @Test
    fun audioFocusOnlyWithSound() {
        assertFalse(AutoplayPolicy.takesAudioFocus(muted = true))
        assertTrue(AutoplayPolicy.takesAudioFocus(muted = false))
    }

    @Test
    fun anErrorStopsAutoplayForThatVideoAndNeverRetriesByItself() {
        val s = AutoplaySession()
        assertTrue(s.settle(7, VideoAutoplay.MUTED, plain).play)
        s.onFailed(7)
        // Back on it later in the session: it is loaded to show its error, never played by itself.
        assertEquals(AutoplayStart(play = false, muted = true, fromMs = 0), s.settle(7, VideoAutoplay.MUTED, plain))
        assertFalse(s.settle(7, VideoAutoplay.WITH_SOUND, plain).play)
        // Other videos still autoplay.
        assertTrue(s.settle(8, VideoAutoplay.MUTED, plain).play)
        // A failed video never resumes after the sheet either.
        s.settle(7, VideoAutoplay.MUTED, plain)
        assertNull(s.onSheet(full = true, playing = false))
        assertNull(s.onSheet(full = false, playing = false))
    }

    @Test
    fun comingBackToTheSameVideoKeepsItsPlaceAndDoesNotRestart() {
        // The viewer was left (another screen opened over it, or the app went to the background) at 12.5 s.
        val s = AutoplaySession()
        s.settle(5, VideoAutoplay.MUTED, plain)
        s.onLeave(5, 12_500)
        // Rebuilt on return, from the saved state: paused where it was, still muted, no restart from 0.
        val back = AutoplaySession.restore(s.save())
        assertEquals(AutoplayStart(play = false, muted = true, fromMs = 12_500), back.settle(5, VideoAutoplay.MUTED, plain))
        // Used once: the next visit to it is a fresh one.
        assertEquals(AutoplayStart(play = true, muted = true, fromMs = 0), back.settle(5, VideoAutoplay.MUTED, plain))
    }

    @Test
    fun aSavedPlaceIsDroppedWhenAnotherPageSettles() {
        val s = AutoplaySession()
        s.onLeave(5, 9_000)
        assertEquals(AutoplayStart(play = true, muted = true, fromMs = 0), s.settle(6, VideoAutoplay.MUTED, plain))
        assertEquals(0L, s.settle(5, VideoAutoplay.MUTED, plain).fromMs)
        // A photo settling drops it as well, and leaving on a photo saves nothing.
        s.onLeave(5, 9_000)
        assertNull(s.onSettled(null, VideoAutoplay.MUTED, plain))
        assertEquals(0L, s.settle(5, VideoAutoplay.MUTED, plain).fromMs)
        s.onLeave(null, 0)
        assertNull(AutoplaySession.restore(s.save()).resume)
    }

    @Test
    fun theSessionMuteChoiceSurvivesARebuild() {
        val s = AutoplaySession()
        s.onUserMute(muted = false)
        assertFalse(AutoplaySession.restore(s.save()).settle(1, VideoAutoplay.MUTED, plain).muted)
        val untouched = AutoplaySession.restore(AutoplaySession().save())
        assertNull(untouched.sessionMuted)
        assertNull(untouched.resume)
    }

    @Test
    fun theFullSheetPausesAndResumesOnlyWhatItPaused() {
        val s = AutoplaySession()
        s.settle(1, VideoAutoplay.MUTED, plain)
        assertEquals(SheetAction.PAUSE, s.onSheet(full = true, playing = true))
        assertEquals(SheetAction.RESUME, s.onSheet(full = false, playing = false))
        // Paused by hand before the sheet went up: it stays paused.
        assertNull(s.onSheet(full = true, playing = false))
        assertNull(s.onSheet(full = false, playing = false))
        // A page change in between forgets the pause.
        assertEquals(SheetAction.PAUSE, s.onSheet(full = true, playing = true))
        s.settle(2, VideoAutoplay.MUTED, plain)
        assertNull(s.onSheet(full = false, playing = false))
        // Leaving the app forgets it too: no resume on return.
        assertEquals(SheetAction.PAUSE, s.onSheet(full = true, playing = true))
        s.onLeave(2, 1_000)
        assertNull(s.onSheet(full = false, playing = false))
    }
}

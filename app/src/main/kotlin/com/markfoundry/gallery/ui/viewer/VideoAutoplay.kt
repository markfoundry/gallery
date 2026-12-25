package com.markfoundry.gallery.ui.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.VideoAutoplay
import com.markfoundry.gallery.ui.theme.LocalMotion

/*
 * Video autoplay in the viewer (owner, 12-25: "auto play videos but at silent"). A video starts by itself, from the
 * start, when its page settles, as `videoAutoplayMode` says. Muted takes no audio focus, so another app's music keeps
 * playing; unmuting asks for it. Only the settled page plays (one player, VideoPage.kt). The decisions are
 * [AutoplaySession], plain Kotlin and unit tested; [rememberVideoAutoplay] wires them to the player and the screen.
 */

/** What autoplay must know about the phone: TalkBack (touch exploration) and reduced motion. */
internal data class AutoplayEnv(val touchExploration: Boolean, val reducedMotion: Boolean)

/** How a video that just settled starts: playing or not, with or without sound, and where. */
internal data class AutoplayStart(val play: Boolean, val muted: Boolean, val fromMs: Long)

internal enum class SheetAction { PAUSE, RESUME }

internal object AutoplayPolicy {
    /** Whether [mode] lets a video start by itself here. Muted waits for a tap with TalkBack on or motion reduced. */
    fun modeStarts(mode: VideoAutoplay, env: AutoplayEnv): Boolean = when (mode) {
        VideoAutoplay.OFF -> false
        VideoAutoplay.MUTED -> !env.touchExploration && !env.reducedMotion
        VideoAutoplay.WITH_SOUND -> true
    }

    /** Sound off takes no audio focus, so music from another app keeps playing. */
    fun takesAudioFocus(muted: Boolean): Boolean = !muted
}

/**
 * One viewer session's autoplay state. [sessionMuted] is the user's last tap on the mute button in this viewer (null:
 * none yet): it holds for the next videos and ends with the viewer, never written to the settings. [resume] is where
 * the shown video stood when the viewer was left (another app or screen over it, the screen off), so a rebuilt viewer
 * comes back paused there instead of starting again. Videos that failed to play are never started by themselves again.
 */
internal class AutoplaySession(sessionMuted: Boolean? = null, resume: Resume? = null) {
    data class Resume(val id: Long, val positionMs: Long)

    var sessionMuted: Boolean? = sessionMuted
        private set
    var resume: Resume? = resume
        private set
    private val failed = HashSet<Long>()
    private var pausedBySheet = false

    /** The settled page became the video [id] (null: not a video). Null when there is nothing to start. */
    fun onSettled(id: Long?, mode: VideoAutoplay, env: AutoplayEnv): AutoplayStart? {
        pausedBySheet = false
        val back = resume?.takeIf { it.id == id }
        resume = null
        if (id == null) return null
        val starts = AutoplayPolicy.modeStarts(mode, env)
        return AutoplayStart(
            play = starts && back == null && id !in failed,
            muted = sessionMuted ?: (starts && mode == VideoAutoplay.MUTED),
            fromMs = back?.positionMs ?: 0L,
        )
    }

    fun onUserMute(muted: Boolean) {
        sessionMuted = muted
    }

    /** The player reported an error for [id]: it stops and is not started by itself again in this session. */
    fun onFailed(id: Long) {
        failed += id
        pausedBySheet = false
    }

    /** The viewer is being left with the video [id] (null: none) at [positionMs]. Nothing resumes by itself after. */
    fun onLeave(id: Long?, positionMs: Long) {
        resume = id?.let { Resume(it, positionMs) }
        pausedBySheet = false
    }

    /** The info sheet reached ([full]) or left its full height. It resumes only what it paused. */
    fun onSheet(full: Boolean, playing: Boolean): SheetAction? = when {
        full && playing -> {
            pausedBySheet = true
            SheetAction.PAUSE
        }
        !full && pausedBySheet -> {
            pausedBySheet = false
            SheetAction.RESUME
        }
        else -> null
    }

    /** For `rememberSaveable`: the session mute choice and the resume point. */
    fun save(): LongArray = longArrayOf(
        when (sessionMuted) {
            null -> NONE
            true -> 1L
            false -> 0L
        },
        resume?.id ?: NONE,
        resume?.positionMs ?: 0L,
    )

    companion object {
        private const val NONE = -1L

        fun restore(saved: LongArray): AutoplaySession = AutoplaySession(
            sessionMuted = when (saved.getOrNull(0)) {
                1L -> true
                0L -> false
                else -> null
            },
            resume = saved.getOrNull(1)?.takeIf { it != NONE }?.let { Resume(it, saved.getOrElse(2) { 0L }) },
        )

        val Saver: Saver<AutoplaySession, LongArray> = Saver(save = { it.save() }, restore = { restore(it) })
    }
}

/** The player's audio: a film's sound, as media. Focus is taken only while the sound is on ([AutoplayPolicy]). */
internal val VIDEO_AUDIO: AudioAttributes =
    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

/** The viewer's side of autoplay: [bind] stands in for `ViewerVideo.bind` when the settled page changes. */
@Stable
internal class VideoAutoplayController(private val video: ViewerVideo, private val session: AutoplaySession) {
    internal var mode = VideoAutoplay.MUTED
    internal var env = AutoplayEnv(touchExploration = false, reducedMotion = false)

    /** The settled video's id, or null on a photo. */
    var settledVideoId: Long? = null
        private set

    fun bind(settled: MediaItem?) {
        val item = settled?.takeIf { it.isVideo }
        settledVideoId = item?.id
        val start = session.onSettled(item?.id, mode, env)
        if (item == null || start == null) {
            // A Motion Photo's clip plays with this session's sound choice (sound on until the user mutes a video).
            video.applyMute(session.sessionMuted ?: false)
            video.bind(null, autoplay = false)
            return
        }
        video.applyMute(start.muted)
        video.bind(item, start.play, start.fromMs)
    }

    internal fun onSheet(full: Boolean) {
        when (session.onSheet(full, video.isPlaying)) {
            SheetAction.PAUSE -> video.pause()
            SheetAction.RESUME -> if (!video.isPlaying) video.togglePlay()
            null -> Unit
        }
    }

    internal fun onLeave() {
        video.syncPosition()
        session.onLeave(settledVideoId?.takeIf { it == video.loadedId }, video.positionMs)
        video.pause()
    }

    internal fun onFailed(id: Long) {
        session.onFailed(id)
        video.pause()
    }

    internal fun onUserMute(muted: Boolean) = session.onUserMute(muted)
}

/**
 * Autoplay for the viewer's one [video]. [touchExploration]: TalkBack is on. [sheetFull]: the info sheet is at its full
 * height, which pauses playback (it comes back when the sheet goes down, if the sheet paused it). Leaving the app or
 * the viewer pauses and remembers the place; nothing resumes by itself. A player error stops it, with no retry.
 */
@Composable
internal fun rememberVideoAutoplay(video: ViewerVideo, mode: VideoAutoplay, touchExploration: Boolean, sheetFull: Boolean): VideoAutoplayController {
    val reduced = LocalMotion.current.reduced
    val session = rememberSaveable(saver = AutoplaySession.Saver) { AutoplaySession() }
    val controller = remember(video, session) { VideoAutoplayController(video, session) }
    // Before the viewer's settle effect runs: it reads both when it binds.
    SideEffect {
        controller.mode = mode
        controller.env = AutoplayEnv(touchExploration, reduced)
    }
    DisposableEffect(video, controller) {
        video.onUserMute = controller::onUserMute
        onDispose { video.onUserMute = null }
    }
    LaunchedEffect(video, controller) {
        snapshotFlow { if (video.failed) video.loadedId else null }.collect { id -> if (id != null) controller.onFailed(id) }
    }
    LaunchedEffect(controller, sheetFull) { controller.onSheet(sheetFull) }
    LifecycleResumeEffect(video, controller) { onPauseOrDispose { controller.onLeave() } }
    return controller
}

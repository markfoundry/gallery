package com.markfoundry.gallery.ui.audio

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.MusicOff
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOn
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Share
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import androidx.compose.material3.Scaffold
import com.markfoundry.gallery.ui.components.dot.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.components.formatDuration
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.viewer.ViewerText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where Utilities > Audio stands: whether audio can be listed, and how many files there are (null until counted). */
data class AudioSummary(val granted: Boolean, val count: Int?) {
    val visible: Boolean get() = AudioAccess.showRow(granted, count)
}

/** Whether audio can be listed and how many files there are, checked again on every return to the app. */
@Composable
fun rememberAudioSummary(): AudioSummary {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(audioGranted(context)) }
    var count by remember { mutableStateOf<Int?>(null) }
    LifecycleResumeEffect(Unit) {
        granted = audioGranted(context)
        onPauseOrDispose {}
    }
    LaunchedEffect(granted) {
        count = if (granted) withContext(Dispatchers.IO) { AudioSource.count(context) } else null
    }
    return AudioSummary(granted, count)
}

private fun audioGranted(context: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(context, AudioAccess.permission(Build.VERSION.SDK_INT)) == android.content.pm.PackageManager.PERMISSION_GRANTED

/** The Utilities tab's Audio row (a list of files, not a collection of tiles): "12 files", or how to allow it. */
@Composable
fun AudioLibraryRow(summary: AudioSummary, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    SegmentedListItem(
        headline = "Audio",
        supporting = when {
            !summary.granted -> "Music, recordings and voice notes"
            summary.count == 1 -> "1 file"
            else -> "${summary.count ?: 0} files"
        },
        shape = GalleryShape.l,
        icon = Icons.Outlined.LibraryMusic,
        onClick = onOpen,
        trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        modifier = modifier,
    )
}

/**
 * Utilities > Audio (route `audio`): asks for audio access when it opens (never earlier), lists the files newest first
 * and opens one in the player. The player is a page inside this entry; system back returns to the list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioEntry(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val sdk = Build.VERSION.SDK_INT
    val permission = AudioAccess.permission(sdk)
    var asked by rememberSaveable { mutableStateOf(false) }
    var granted by remember { mutableStateOf(audioGranted(context)) }
    var reload by remember { mutableStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        asked = true
        granted = ok
    }
    LifecycleResumeEffect(Unit) {
        granted = audioGranted(context)
        reload++
        onPauseOrDispose {}
    }
    val rationale = activity?.shouldShowRequestPermissionRationale(permission) == true
    val state = AudioAccess.state(sdk, granted, granted, asked, rationale)
    LaunchedEffect(state) { if (state == AudioAccess.State.ASK) request.launch(permission) }

    val tracks by produceState<List<AudioTrack>?>(null, granted, reload) {
        value = if (granted) withContext(Dispatchers.IO) { AudioSource.read(context) } ?: value ?: emptyList() else null
    }
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }
    val open = tracks?.firstOrNull { it.id == openId }
    BackHandler(open != null) { openId = null }

    AnimatedContent(open, label = "audioPage") { track ->
        if (track != null) {
            AudioPlayerScreen(
                track,
                onBack = { openId = null },
                onOpenWith = { AudioIntents.openWith(context, track) },
                onShare = { AudioIntents.share(context, track) },
            )
        } else {
            val scroll = TopAppBarDefaults.pinnedScrollBehavior()
            Scaffold(
                modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
                contentWindowInsets = WindowInsets(0),
                topBar = { PushedTopBar("Audio", onBack, scroll) },
            ) { padding ->
                val list = tracks
                when {
                    state == AudioAccess.State.DENIED || state == AudioAccess.State.DENIED_FOREVER -> EmptyState(
                        Icons.Outlined.MusicOff,
                        "Allow audio",
                        Modifier.padding(padding),
                        body = "${AppInfo.NAME} lists your music, recordings and voice notes only if you allow it. Nothing leaves this phone.",
                        actionLabel = if (state == AudioAccess.State.DENIED) "Allow audio" else "Open settings",
                        onAction = {
                            if (state == AudioAccess.State.DENIED) {
                                request.launch(permission)
                            } else {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                                }
                            }
                        },
                    )
                    !granted || list == null -> EmptyState(Icons.Outlined.LibraryMusic, "Looking for audio", Modifier.padding(padding), tone = EmptyTone.WORKING)
                    list.isEmpty() -> EmptyState(
                        Icons.Outlined.LibraryMusic,
                        "No audio files",
                        Modifier.padding(padding),
                        body = "Music, recordings and voice notes on this phone appear here.",
                    )
                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = Spacing.screenMargin,
                            end = Spacing.screenMargin,
                            top = padding.calculateTopPadding(),
                            bottom = Spacing.m,
                        ),
                        verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
                    ) {
                        itemsIndexed(list, key = { _, t -> t.id }) { i, t ->
                            SegmentedListItem(
                                headline = t.title,
                                supporting = AudioText.row(t),
                                shape = segmentShape(i, list.size),
                                icon = Icons.Outlined.MusicNote,
                                onClick = { openId = t.id },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The audio player (owner request): the file's name and artist under a music well, a seek bar with elapsed and
 * total time, back and forward 10 s, play and pause, speed and loop; Info shows format, length, bit rate and size.
 * Stops when the screen goes and pauses when the app leaves the foreground ([rememberAudioPlayback]). A file the phone
 * cannot play says so and offers another app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioPlayerScreen(track: AudioTrack, onBack: () -> Unit, onOpenWith: (() -> Unit)?, onShare: (() -> Unit)?) {
    val context = LocalContext.current
    val playback = rememberAudioPlayback()
    LaunchedEffect(track.uri) { playback.load(track.uri, track.durationMs, autoplay = true) }
    // What the file's own tags say when MediaStore had less (an "Open with" file has only a name).
    val details by produceState(track, track.uri) { value = withContext(Dispatchers.IO) { AudioDetails.complete(context, track) } }
    var info by remember { mutableStateOf(false) }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            PushedTopBar(
                details.title,
                onBack,
                scroll,
                actions = {
                    ToolbarIconButton(ToolbarAction("Info", Icons.Outlined.Info, { info = true }))
                    if (onShare != null) ToolbarIconButton(ToolbarAction("Share", Icons.Outlined.Share, onShare))
                },
            )
        },
    ) { padding ->
        if (playback.failed) {
            EmptyState(
                Icons.Outlined.MusicOff,
                "This audio can't be played here",
                Modifier.padding(padding),
                body = AudioText.formatLine(details).ifEmpty { null },
                actionLabel = if (onOpenWith != null) "Open with another app" else null,
                onAction = onOpenWith,
            )
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = Spacing.l, vertical = Spacing.l),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(Spacing.xl))
            IconWell(Icons.Outlined.MusicNote, size = WellSize.LARGE)
            Spacer(Modifier.height(Spacing.l))
            Text(details.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val by = listOfNotNull(details.artist, details.album).joinToString(" · ")
            Text(
                by.ifEmpty { AudioText.formatLine(details) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Spacing.xs),
            )
            Spacer(Modifier.height(Spacing.xl))
            SeekRow(playback)
            Row(
                Modifier.fillMaxWidth().padding(top = Spacing.m),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarIconButton(ToolbarAction("Back 10 seconds", Icons.Outlined.Replay10, { playback.seekBy(-AUDIO_SKIP_MS) }))
                FilledIconButton(
                    onClick = playback::toggle,
                    modifier = Modifier.size(ViewerSizes.playButton),
                ) {
                    val icon = when {
                        playback.ended -> Icons.Filled.Replay
                        playback.isPlaying -> Icons.Filled.Pause
                        else -> Icons.Filled.PlayArrow
                    }
                    val label = when {
                        playback.ended -> "Play again"
                        playback.isPlaying -> "Pause"
                        else -> "Play"
                    }
                    Icon(icon, contentDescription = label, modifier = Modifier.size(Spacing.xl))
                }
                ToolbarIconButton(ToolbarAction("Forward 10 seconds", Icons.Outlined.Forward10, { playback.seekBy(AUDIO_SKIP_MS) }))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = Spacing.s),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SpeedChoice(playback)
                IconButton(
                    onClick = playback::toggleLoop,
                    modifier = Modifier.semantics { stateDescription = if (playback.loop) "On" else "Off" },
                ) {
                    Icon(
                        if (playback.loop) Icons.Outlined.RepeatOn else Icons.Outlined.Repeat,
                        contentDescription = if (playback.loop) "Loop, on" else "Loop, off",
                        tint = if (playback.loop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onOpenWith != null) ToolbarIconButton(ToolbarAction("Open with another app", Icons.AutoMirrored.Outlined.OpenInNew, onOpenWith))
            }
        }
    }
    if (info) {
        ModalBottomSheet(onDismissRequest = { info = false }) {
            Column(Modifier.padding(horizontal = Spacing.screenMargin).padding(bottom = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
                val rows = AudioText.info(details)
                rows.forEachIndexed { i, (label, value) ->
                    SegmentedListItem(headline = value, supporting = label, shape = segmentShape(i, rows.size))
                }
            }
        }
    }
}

@Composable
private fun SeekRow(playback: AudioPlayback) {
    val duration = playback.durationMs.coerceAtLeast(1L)
    val progress = (playback.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val tnum = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = progress,
            onValueChange = { playback.seekTo((it * duration).toLong()) },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = ViewerText.seekDescription(playback.positionMs, playback.durationMs)
            },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(formatDuration(playback.positionMs), style = tnum, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = Spacing.xxl))
            Spacer(Modifier.weight(1f))
            Text(formatDuration(playback.durationMs), style = tnum, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpeedChoice(playback: AudioPlayback) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Speed, ${ViewerText.speed(playback.speed)}" }) {
            Text(ViewerText.speed(playback.speed), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            for (s in AUDIO_SPEEDS) {
                DropdownMenuItem(
                    text = { Text(ViewerText.speed(s), fontWeight = if (s == playback.speed) FontWeight.SemiBold else null) },
                    onClick = {
                        open = false
                        playback.changeSpeed(s)
                    },
                )
            }
        }
    }
}

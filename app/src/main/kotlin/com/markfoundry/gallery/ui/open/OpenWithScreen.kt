package com.markfoundry.gallery.ui.open

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import android.net.Uri
import android.os.FileUriExposedException
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.domain.FormatKind
import com.markfoundry.gallery.domain.FormatSniffer
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.settings.ViewerBackground
import com.markfoundry.gallery.ui.audio.AudioPlayerScreen
import com.markfoundry.gallery.ui.audio.AudioTrack
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.ScreenToolbar
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.OnBlack
import com.markfoundry.gallery.ui.privacy.BlurredViewerPage
import com.markfoundry.gallery.ui.privacy.CoveredPage
import com.markfoundry.gallery.ui.privacy.PageAction
import com.markfoundry.gallery.ui.privacy.SecureViewerPages
import com.markfoundry.gallery.ui.privacy.ViewerVeil
import com.markfoundry.gallery.ui.privacy.RevealWords
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.privacy.rememberViewerVeil
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.viewer.ImageProblem
import com.markfoundry.gallery.ui.viewer.ImageProblemState
import com.markfoundry.gallery.ui.viewer.PagePose
import com.markfoundry.gallery.ui.viewer.VideoControls
import com.markfoundry.gallery.ui.viewer.VideoPage
import com.markfoundry.gallery.ui.viewer.ViewerSystemBars
import com.markfoundry.gallery.ui.viewer.ZoomableImage
import com.markfoundry.gallery.ui.viewer.rememberViewerVideo
import com.markfoundry.gallery.ui.viewer.rememberZoomState
import com.markfoundry.gallery.ui.viewer.viewerColors
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One handed-over file, as far as the app could tell: [gone] when it could not be read at all. */
internal data class Opened(
    val uri: Uri,
    val mime: String,
    val name: String,
    val sizeBytes: Long,
    val kind: FormatKind?,
    val gone: Boolean,
    val index: Int,
    /** What the file's header said (null: not known), for "GIF (animated)". */
    val animated: Boolean? = null,
    /** The library's folder key of the file ("DCIM/Camera/") when it is known (a drive's photo, or a MediaStore Uri's RELATIVE_PATH), for the private-folder rule. */
    val folder: String = "",
    /** The album name that goes with [folder] when the Uri says it, else "". */
    val bucket: String = "",
    /** The library id "Open in" hands to the app's own viewer, or null (no button): see [OpenInApp.offered]. */
    val libraryId: Long? = null,
) {
    /** As a library-shaped item for the viewer's pages: negative id, its own Uri, no date; its folder when known. */
    fun item(): MediaItem = MediaItem(
        id = idAt(index), isVideo = kind == FormatKind.VIDEO, mime = mime, name = name, takenMs = 0, dateSource = DateSource.UNKNOWN,
        sizeBytes = sizeBytes, width = 0, height = 0, durationMs = 0, bucket = bucket, relativePath = folder, favorite = false, source = uri,
    )

    fun track(): AudioTrack = AudioTrack(idAt(index), FormatSupport.extension(name).let { name.removeSuffix(".$it") }.ifEmpty { name }, name, 0, sizeBytes, mime, 0, source = uri)

    companion object {
        /** The id [item] gives the file at [index] (negative: it is not the library's). */
        fun idAt(index: Int): Long = -(index + 1L)
    }
}

/** What another app handed over: one audio file plays in the audio player; photos and videos open in a pager. */
@Composable
internal fun OpenWithScreen(incoming: List<Incoming>, onClose: () -> Unit, blurInViewer: Boolean = false) {
    val context = LocalContext.current
    val opened by produceState<Resolved<Opened>?>(null, incoming) {
        // What is this app's own (its private folders, its own file provider) is dropped before anything is shown, whoever sent it and
        // with whatever grant: Share and Open with would hand it on (OwnFiles). Built once, here, off the main thread.
        val (own, theirs) = withContext(Dispatchers.IO) {
            val own = OwnFiles.of(context)
            own to incoming.filterNot { own.rejects(it.uri) }
        }
        // The first file shows as soon as it is read; many files, or one a slow provider holds, no longer keep the screen black.
        OpenResolve.all(theirs, ResolveWork, late = ::unanswered) { i, inc -> resolve(context, inc, i, own) }.collect { value = it }
    }
    val list = opened?.items
    val complete = opened?.complete == true
    when {
        list == null -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) { SlowSpinner() }
        complete && (list.isEmpty() || list.all { it.gone }) -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
            EmptyState(
                Icons.Outlined.BrokenImage,
                if (list.isEmpty()) "Nothing to open" else "This file is no longer available",
                body = "The app that shared it may have moved it or taken back access.",
                actionLabel = "Close",
                onAction = onClose,
            )
        }
        complete && list.size == 1 && list[0].kind == FormatKind.AUDIO -> {
            val track = list[0].track()
            AudioPlayerScreen(
                track,
                onBack = onClose,
                onOpenWith = { HandOff.openWith(context, track.uri, track.mime) },
                onShare = { HandOff.share(context, listOf(track.uri), track.mime) },
            )
        }
        else -> {
            // blurfix2: the first file handed over is the one the user opened; the others are reached by swiping.
            val veil = rememberViewerVeil(blurInViewer, list.first().item().id)
            ExternalViewer(list, onClose, veil = remember(veil) { ExternalVeil(veil) })
        }
    }
}

/**
 * A drive's private folders in the standalone viewer (docs/PRIVATE-BLUR.md): [veil] covers the pages of blurred folders
 * until tapped (`Opened.folder` is the key it asks about), and [picture] draws the blurred tile of one (null: the library's own,
 * which loads the tile from the file's Uri).
 */
internal class ExternalVeil(val veil: ViewerVeil, val picture: (@Composable (Opened, Modifier) -> Unit)? = null)

/**
 * The standalone viewer: swipes only through the handed-over items, zooms photos, plays videos (the library
 * viewer's own pages), shows each file's name, and offers Share and Open with another app. No trash, favourite or
 * edit here: the file is another app's until it is opened in this one. A photo or video that is also in the library
 * (a MediaStore Uri, full access, not in a private folder) adds "Open in <app>", which hands it to the library's own viewer.
 */
@Composable
internal fun ExternalViewer(items: List<Opened>, onClose: () -> Unit, startIndex: Int = 0, veil: ExternalVeil? = null) {
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, items.lastIndex.coerceAtLeast(0))) { items.size }
    val video = rememberViewerVideo(muted = false, loop = false)
    val colors = viewerColors(ViewerBackground.BLACK)
    var chrome by remember { mutableStateOf(true) }
    // As the library viewer: light status and navigation icons over the black page (dark on black were invisible in the light theme), and the bars leave with the chrome.
    ViewerSystemBars(visible = chrome, lightIcons = colors.lightIcons)
    val height = remember { mutableFloatStateOf(0f) }
    val pose = remember {
        PagePose(
            drag = mutableStateOf(Offset.Zero),
            height = height,
            sheet = mutableFloatStateOf(0f),
            sheetHalf = mutableFloatStateOf(0f),
            topChrome = mutableFloatStateOf(0f),
        )
    }
    val current = items[pager.settledPage.coerceIn(0, items.lastIndex)]
    // A page the veil still covers plays and loads nothing, and a page reached by swiping asks the Vault's lock to show
    // (blurfix2); one shown sharp from a blurred folder, or half visible during a swipe, is kept out of the Recents card.
    val currentItem = remember(current) { current.item() }
    val currentCovered = veil != null && veil.veil.covers(currentItem)
    val revealGate = rememberRevealGate(onOpenVault = null) { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    if (veil != null) {
        SecureViewerPages(
            onScreen = {
                val shown = pager.layoutInfo.visiblePagesInfo.mapNotNull { items.getOrNull(it.index)?.item() }
                shown + currentItem
            },
            covered = veil.veil::covers,
        )
    }
    LaunchedEffect(pager.settledPage, currentCovered) {
        video.bind(currentItem.takeIf { current.kind == FormatKind.VIDEO && !current.gone && !currentCovered }, autoplay = true)
    }
    Box(Modifier.fillMaxSize().background(colors.background).onSizeChanged { height.floatValue = it.height.toFloat() }) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { items[it].index }) { page ->
            val o = items[page]
            val item = remember(o) { o.item() }
            val openWith = { HandOff.openWith(context, o.uri, o.mime) }
            val share = { HandOff.share(context, listOf(o.uri), o.mime) }
            when {
                veil != null && !o.gone && veil.veil.covers(item) -> {
                    val reveal = { if (veil.veil.needsGate(item)) revealGate.request(RevealWords.one(item.isVideo)) { veil.veil.reveal(item.id) } else veil.veil.reveal(item.id) }
                    val draw = veil.picture
                    if (draw != null) BlurredViewerPage(item, onReveal = reveal, picture = { draw(o, it) }) else BlurredViewerPage(item, onReveal = reveal)
                }
                o.gone -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ImageProblemState(ImageProblem.MISSING, FormatSupport.label(o.mime, o.name), null, null, null)
                }
                o.kind == FormatKind.IMAGE -> ZoomableImage(
                    item = item,
                    state = rememberZoomState(),
                    isCurrent = page == pager.settledPage,
                    doubleTapScale = DOUBLE_TAP_SCALE,
                    description = o.name.ifEmpty { "Photo" },
                    pose = pose,
                    dismissing = false,
                    tileCorner = Spacing.s,
                    shared = false,
                    onTap = { chrome = !chrome },
                    onPrevious = {},
                    onNext = {},
                    onClose = onClose,
                    onRemoveMissing = {},
                    onOpenWith = { openWith() },
                    onShare = { share() },
                )
                o.kind == FormatKind.VIDEO -> VideoPage(
                    item = item,
                    video = video,
                    alwaysShowControls = false,
                    description = o.name.ifEmpty { "Video" },
                    pose = pose,
                    dismissing = false,
                    tileCorner = Spacing.s,
                    shared = false,
                    onTap = { chrome = !chrome },
                    onOpenWith = { openWith() },
                    onShare = { share() },
                )
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ImageProblemState(ImageProblem.UNSUPPORTED, FormatSupport.label(o.mime, o.name), { openWith() }, { share() }, null)
                }
            }
        }
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(colors.scrim)
                    .statusBarsPadding()
                    .padding(horizontal = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onClose), tint = colors.content)
                Column(Modifier.weight(1f).padding(horizontal = Spacing.s)) {
                    Text(if (currentCovered) "Blurred ${if (current.kind == FormatKind.VIDEO) "video" else "photo"}" else current.name.ifEmpty { "Shared file" }, color = colors.content, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = listOfNotNull(
                        FormatSupport.label(current.mime, current.name, current.animated).ifEmpty { null }.takeIf { !currentCovered },
                        if (items.size > 1) "${pager.settledPage + 1} of ${items.size}" else null,
                    ).joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, color = colors.contentVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
                if (!current.gone && CoveredPage.offers(PageAction.SHARE, currentCovered)) {
                    ToolbarIconButton(ToolbarAction("Share", Icons.Outlined.Share, { HandOff.share(context, listOf(current.uri), current.mime) }), tint = colors.content)
                }
                if (!current.gone && CoveredPage.offers(PageAction.OPEN_WITH, currentCovered)) {
                    ToolbarIconButton(ToolbarAction("Open with another app", Icons.AutoMirrored.Outlined.OpenInNew, { HandOff.openWith(context, current.uri, current.mime) }), tint = colors.content)
                }
            }
        }
        val openInId = current.libraryId.takeIf { !current.gone && !currentCovered }
        val controls = current.kind == FormatKind.VIDEO && !current.gone && !currentCovered && video.loadedId == currentItem.id && !video.failed
        if (openInId != null || controls) {
            AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (openInId != null) {
                        ScreenToolbar(
                            listOf(ToolbarAction(OpenInApp.label(), Icons.Outlined.PhotoLibrary, { openInApp(context, openInId, onClose) }, testTag = OpenInApp.TAG)),
                            if (controls) Modifier.padding(bottom = Spacing.s) else Modifier.navigationBarsPadding().padding(bottom = Spacing.m),
                            onBlack = true,
                        )
                    }
                    if (controls) VideoControls(video, colors, Modifier.background(colors.scrim).navigationBarsPadding().padding(bottom = Spacing.s))
                }
            }
        }
    }
}

/**
 * "Open in <app>": the main screen opens the library's viewer on the item (a start of the app's own task is wanted here, the user
 * asked for it), and this screen is done, so Back from the library's viewer never lands on it. Nothing to do when it cannot start.
 */
private fun openInApp(context: Context, libraryId: Long, onClose: () -> Unit) {
    val started = try {
        context.startActivity(AppLaunch.viewerIntent(context, libraryId))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
    if (started) onClose()
}

/** The reads of handed-over files: they block in other apps' providers and cannot be interrupted, so a wait that gave up leaves them here. */
private val ResolveWork = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** A file whose provider did not answer in time: shown as not available, with what the sender said about it. */
private fun unanswered(index: Int, inc: Incoming): Opened {
    val uri = Uri.parse(inc.uri)
    val name = uri.lastPathSegment.orEmpty().substringAfterLast('/')
    return Opened(uri, inc.mime ?: "application/octet-stream", name, 0L, FormatSupport.kindOf(inc.mime ?: "", name), gone = true, index = index)
}

/** The wait for the first file, shown only when it is not quick (most are read within a frame or two). */
@Composable
private fun SlowSpinner() {
    val slow by produceState(false) {
        delay(SPINNER_AFTER_MS)
        value = true
    }
    if (slow) OnBlack { CircularProgressIndicator(Modifier.semantics { contentDescription = "Opening" }) }
}

/** Reads what can be known about one handed-over Uri: name, size, a readable stream, and its real MIME type. */
private fun resolve(context: Context, inc: Incoming, index: Int, own: OwnFiles): Opened {
    val uri = Uri.parse(inc.uri)
    val resolver = context.contentResolver
    var name = ""
    var size = 0L
    if (uri.scheme.equals("file", ignoreCase = true)) {
        val f = File(uri.path.orEmpty())
        name = f.name
        size = decodeOrNull { f.length() } ?: 0L
    } else {
        decodeOrNull {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0).orEmpty()
                    size = c.getLong(1)
                }
            }
        }
    }
    if (name.isEmpty()) name = uri.lastPathSegment.orEmpty().substringAfterLast('/')
    // A revoked grant or a deleted file: nothing can be read.
    val head = decodeOrNull {
        resolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(FormatSniffer.HEAD_BYTES)
            var n = 0
            while (n < buf.size) {
                val r = input.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            buf.copyOf(n)
        }
    }
    val providerType = decodeOrNull { resolver.getType(uri) }
    val sniffed = head?.let(FormatSniffer::sniff)
    val mime = OpenRequests.mime(inc.mime, providerType, name, sniffed?.format?.mimes?.first()) ?: "application/octet-stream"
    val (folder, bucket, data) = folderOf(context, uri)
    // A MediaStore row that points into this app's own folders is not a photo another app can hand over (OwnFiles).
    if (data != null && own.rejectsPath(data)) return Opened(Uri.EMPTY, "application/octet-stream", "", 0L, null, gone = true, index = index)
    val kind = FormatSupport.kindOf(mime, name)
    val libraryId = if (head != null && (kind == FormatKind.IMAGE || kind == FormatKind.VIDEO)) OpenInApp.libraryIdOf(context, inc.uri) else null
    return Opened(uri, mime, name, size, kind, gone = head == null, index = index, animated = sniffed?.animated, folder = folder, bucket = bucket, libraryId = libraryId)
}

/**
 * The library folder and album name of a handed-over [uri], or "" and "" when it does not say (docs/PRIVATE-BLUR.md), and for a
 * MediaStore row the path of its file (null when MediaStore would not say).
 */
private fun folderOf(context: Context, uri: Uri): Triple<String, String, String?> {
    if (uri.authority == MediaStore.AUTHORITY) {
        val row = decodeOrNull {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME, MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) Triple(OpenFolders.normalized(c.getString(0)), c.getString(1).orEmpty(), c.getString(2)) else null
            }
        }
        return row ?: Triple("", "", null)
    }
    val id = decodeOrNull { DocumentsContract.getDocumentId(uri) }
    val path = OpenFolders.ofDocument(uri.authority, id).orEmpty()
    return Triple(path, path.trimEnd('/').substringAfterLast('/'), null)
}

/** Share and Open with for handed-over files (only what the sender granted is passed on; no persistable grant). */
internal object HandOff {
    fun openWith(context: Context, uri: Uri, mime: String): Boolean = start(
        context,
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).withoutThisApp(context, "Open with"),
    )

    fun share(context: Context, uris: List<Uri>, mime: String): Boolean {
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        return start(context, Intent.createChooser(send.setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
    }

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: FileUriExposedException) {
        // A `file:` item handed over by an old app: Android refuses to pass such an address on to another app (it checks every app that targets Android 7 or newer).
        false
    }
}

private const val DOUBLE_TAP_SCALE = 2.5f
private const val SPINNER_AFTER_MS = 400L

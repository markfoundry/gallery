package com.markfoundry.gallery.ui.cloudlib

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.colors
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.components.dot.mono
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import java.util.Locale
import kotlinx.coroutines.launch

/** What a button of the card does. */
enum class RestoreAction(val label: String) {
    STOP(RestoreText.STOP),
    CONTINUE(RestoreText.CONTINUE),
    CLEAR(RestoreText.CLEAR),
    SHOW_THEM(RestoreText.SHOW_THEM),
    TRY_AGAIN(RestoreText.TRY_AGAIN),
    OPEN_BACKUP(RestoreText.OPEN_BACKUP),
}

/**
 * What the restore card says for a [RestoreState] (design 1 D): the headline, the lines under it, the progress while it goes (0 to 1) and the buttons.
 * [spoken] is what TalkBack is told (it changes every 10% while going, so the live region does not speak on every file). [clearAsks]: Clear asks
 * first, as it deletes the files not finished yet (a restore that did not finish).
 */
data class RestoreCardPage(
    val headline: String,
    val details: List<String>,
    val progress: Float?,
    val actions: List<RestoreAction>,
    val tone: BannerTone,
    val spoken: String,
    val clearAsks: Boolean = false,
) {
    companion object {
        /**
         * What the card says under its buttons about the last tap that changed nothing, given what was [said] on which card: only on that card
         * (a status of the card since is a card of its own, and the line is gone with it).
         */
        fun heldOn(said: Pair<RestoreStatus, String>?, status: RestoreStatus): String? = said?.takeIf { it.first == status }?.second

        /**
         * The first button of a warning card is its filled one (what to do about it); every other button is a text button, Clear last. Clear is
         * never the filled one, even alone: it gives the restore up.
         */
        fun leads(index: Int, action: RestoreAction, tone: BannerTone): Boolean = index == 0 && tone == BannerTone.WARNING && action != RestoreAction.CLEAR

        /** The card for [state], or null when no restore is queued (no card). [canOpenBackup]: false on the Back up page itself (no Open Back up there). */
        fun of(state: RestoreState, locale: Locale = Locale.getDefault(), canOpenBackup: Boolean = true): RestoreCardPage? {
            if (state.status == RestoreStatus.IDLE) return null
            val headline = when (state.status) {
                RestoreStatus.IDLE -> return null
                RestoreStatus.GOING -> RestoreText.going(state, locale)
                RestoreStatus.PAUSED_NETWORK -> RestoreText.pausedNetwork(state, locale)
                RestoreStatus.PAUSED_SYSTEM -> RestoreText.pausedSystem(state, locale)
                RestoreStatus.PAUSED_BACKUP -> RestoreText.pausedBackup(state, locale)
                RestoreStatus.CANNOT_TELL -> RestoreText.cannotTell(state, locale)
                RestoreStatus.NO_ROOM -> RestoreText.noRoomStopped(state.needBytes, locale)
                RestoreStatus.STOPPED -> RestoreText.stopped(state, locale)
                RestoreStatus.REFUSED -> RestoreText.refused(state.refused, state, locale)
                RestoreStatus.BAD_ANSWERS -> RestoreText.badAnswers(state, locale)
                RestoreStatus.DONE -> RestoreText.done(state, locale)
            }
            val going = state.status == RestoreStatus.GOING
            // "6 already on this phone" is a line of its own while it goes; the end says it in the headline.
            val details = buildList {
                if (going && state.alreadyHere > 0) add(RestoreText.alreadyHere(state.alreadyHere, locale))
                if (state.inTrash > 0) add(RestoreText.inTrash(state.inTrash, locale))
                if (state.datesNotKept > 0) add(RestoreText.datesNotKept(state.datesNotKept, locale))
            }
            val actions = when (state.status) {
                RestoreStatus.IDLE -> emptyList()
                RestoreStatus.GOING -> listOf(RestoreAction.STOP)
                // Every pause goes on from a tap; "try again" in the words of a phone that did not answer is Continue too (Try again requeues failed items only).
                // Clear is always there too: a new restore waits until this one is cleared, so no card may be a dead end.
                RestoreStatus.PAUSED_NETWORK, RestoreStatus.PAUSED_SYSTEM, RestoreStatus.PAUSED_BACKUP, RestoreStatus.CANNOT_TELL, RestoreStatus.NO_ROOM, RestoreStatus.STOPPED ->
                    listOf(RestoreAction.CONTINUE, RestoreAction.CLEAR)
                // Once the bucket is put right (in Back up), Continue goes on from where it stopped.
                RestoreStatus.REFUSED -> listOf(RestoreAction.CONTINUE, RestoreAction.OPEN_BACKUP, RestoreAction.CLEAR)
                RestoreStatus.BAD_ANSWERS -> listOf(RestoreAction.CLEAR)
                RestoreStatus.DONE -> if (state.failedCount > 0) listOf(RestoreAction.SHOW_THEM, RestoreAction.TRY_AGAIN, RestoreAction.CLEAR) else listOf(RestoreAction.CLEAR)
            }.filter { canOpenBackup || it != RestoreAction.OPEN_BACKUP }
            val tone = when (state.status) {
                // Something the user may have to put right first (room, access, the bucket) is a warning; a pause that goes on by a tap is not.
                RestoreStatus.NO_ROOM, RestoreStatus.CANNOT_TELL, RestoreStatus.REFUSED, RestoreStatus.BAD_ANSWERS -> BannerTone.WARNING
                RestoreStatus.DONE -> if (state.failedCount > 0) BannerTone.WARNING else BannerTone.INFO
                else -> BannerTone.INFO
            }
            val clearAsks = RestoreAction.CLEAR in actions && state.status != RestoreStatus.DONE
            return RestoreCardPage(headline, details, if (going) RestoreText.percent(state) / 100f else null, actions, tone, RestoreText.spoken(state, headline), clearAsks)
        }
    }
}

/**
 * The restore card (design 1 D), shown at the top of the library and the Back up page while a restore is queued: where it is, why it stopped, and the
 * buttons that go on. It reads the queue's own state, so it survives leaving the screen. The buttons wrap onto lines of their own at a large font.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RestoreCard(
    restore: RestoreQueue,
    onShowFailed: () -> Unit,
    // Null on the Back up page itself: no Open Back up button there.
    onOpenBackup: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val state by restore.state.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    // Why the last tap changed nothing (a network the restore may not use, a restore that did not stop), with the card it was said on: gone with
    // the next change of the card. The card it was said on is kept, as Clear's answer comes after its own change of the card.
    var said by remember { mutableStateOf<Pair<RestoreStatus, String>?>(null) }
    LaunchedEffect(state.status) { if (said?.first != state.status) said = null }
    var asking by remember { mutableStateOf(false) }
    val page = RestoreCardPage.of(state, locale, canOpenBackup = onOpenBackup != null) ?: return
    val clear = {
        scope.launch { if (!restore.clearNow()) said = restore.state.value.status to RestoreText.DID_NOT_STOP }
        Unit
    }
    val dot = LocalUiStyle.current.isDot
    val scheme = MaterialTheme.colorScheme
    val outlined = dot && page.tone != BannerTone.WARNING
    val (container, content) = if (outlined) Color.Transparent to scheme.onSurface else page.tone.colors(scheme)
    Surface(
        color = container,
        contentColor = content,
        shape = if (dot) DotContainerShape else GalleryShape.l,
        modifier = modifier.fillMaxWidth().then(if (outlined) Modifier.dotOutline() else Modifier),
    ) {
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.sm, bottom = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            val body = MaterialTheme.typography.bodyMedium
            // The live region speaks the page's own words (every 10% while going), not the headline that changes with every file.
            Text(
                page.headline,
                style = if (dot) body.mono() else body,
                modifier = Modifier.padding(end = Spacing.s).semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = page.spoken
                },
            )
            for (line in page.details) {
                Text(line, style = if (dot) MaterialTheme.typography.bodySmall.mono() else MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = Spacing.s))
            }
            RestoreCardPage.heldOn(said, state.status)?.let { why ->
                Text(
                    why,
                    style = if (dot) MaterialTheme.typography.bodySmall.mono() else MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(end = Spacing.s).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            page.progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(end = Spacing.s, top = Spacing.xs)) }
            if (page.actions.isNotEmpty()) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.End)) {
                    page.actions.forEachIndexed { i, action ->
                        val onClick: () -> Unit = {
                            when (action) {
                                RestoreAction.STOP -> restore.stop()
                                RestoreAction.CONTINUE -> {
                                    val held = RestoreText.network(restore.networkNow(state.allowMetered), atStart = false)
                                    said = held?.let { state.status to it }
                                    if (held == null) restore.continueNow()
                                }
                                // A restore that did not finish asks first: Clear deletes its files not finished yet.
                                RestoreAction.CLEAR -> if (page.clearAsks) asking = true else clear()
                                RestoreAction.SHOW_THEM -> onShowFailed()
                                RestoreAction.TRY_AGAIN -> {
                                    val held = RestoreText.network(restore.networkNow(state.allowMetered), atStart = false)
                                    said = held?.let { state.status to it }
                                    if (held == null) restore.retryFailed()
                                }
                                RestoreAction.OPEN_BACKUP -> onOpenBackup?.invoke()
                            }
                        }
                        val size = Modifier.heightIn(min = Spacing.touchTarget)
                        if (RestoreCardPage.leads(i, action, page.tone)) {
                            // What to do about a warning is the one filled button, in the card's colours swapped (as a Banner's).
                            FilledTonalButton(
                                onClick = onClick, modifier = size,
                                colors = ButtonDefaults.filledTonalButtonColors(containerColor = scheme.onErrorContainer, contentColor = scheme.errorContainer),
                            ) { Text(dotCase(action.label)) }
                        } else {
                            TextButton(onClick = onClick, modifier = size, colors = ButtonDefaults.textButtonColors(contentColor = content)) { Text(dotCase(action.label)) }
                        }
                    }
                }
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(RestoreText.CLEAR_ASK_TITLE) },
            text = { Text(RestoreText.CLEAR_ASK_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    clear()
                }) { Text(dotCase(RestoreText.CLEAR)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(dotCase(RestoreText.CANCEL)) } },
        )
    }
}

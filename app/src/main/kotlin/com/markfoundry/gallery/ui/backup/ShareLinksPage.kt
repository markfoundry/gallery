package com.markfoundry.gallery.ui.backup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.cloudlib.ShareClip
import com.markfoundry.gallery.ui.cloudlib.ShareWords
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.settings.NavRow
import com.markfoundry.gallery.ui.settings.RowSurface
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareState
import java.time.ZoneId
import java.util.Locale

/**
 * Back up photos > Share links (sealed-bucket/spec/WEB_SHARING.md section 7): the share site row, then the links made on this phone for the destination, newest first,
 * each with what it holds, its state, when it was made and when it ends, and Copy link, Cancel link (a live tier 2 link of the service allowed now) and
 * Remove from list. Cancel all links shows once the share service is ready. Every change asks first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareLinksPage(onClose: () -> Unit) {
    var site by rememberSaveable { mutableStateOf(false) }
    if (site) {
        ShareSitePage(onClose = { site = false })
        return
    }
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val model = remember(context) { ShareLinksModel(phoneLinksParts(context), scope) }
    LaunchedEffect(model) { model.reload() }
    // Leaving the page ends a call to the service that is waiting.
    DisposableEffect(model) { onDispose { model.stop() } }
    BackHandler(onBack = onClose)
    val state by model.state.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<ShareRecord?>(null) }
    var cancelling by remember { mutableStateOf<ShareRecord?>(null) }
    var cancellingAll by remember { mutableStateOf(false) }
    var startingOver by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val ready = state as? LinksState.Ready

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { PushedTopBar(ShareLinksText.TITLE, onClose, scroll) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = Spacing.centredSide(maxWidth)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = side, end = side, top = padding.calculateTopPadding(), bottom = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
            ) {
                item(key = "site") {
                    NavRow(
                        title = ShareLinksText.SITE_ROW,
                        summary = ShareLinksText.siteSummary(ready?.site),
                        shape = segmentShape(0, 1),
                        onClick = { site = true },
                        icon = Icons.Outlined.Public,
                        enabled = ready != null,
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
                item(key = "label") { GroupLabel(ShareLinksText.YOUR_LINKS, Modifier.padding(top = Spacing.sm)) }
                when (val s = state) {
                    LinksState.Reading -> item(key = "reading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    LinksState.NoKeys -> item(key = "no-keys") { Note(ShareLinksText.NO_KEYS) }
                    LinksState.Unusable -> item(key = "unusable") { Note(ShareLinksText.UNUSABLE) }
                    is LinksState.Ready -> {
                        if (s.unreadable) {
                            item(key = "unreadable") {
                                Column {
                                    Note(ShareLinksText.UNREADABLE)
                                    OutlinedButton(
                                        onClick = { startingOver = true },
                                        enabled = !s.busy,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget),
                                    ) { Text(dotCase(ShareLinksText.START_OVER)) }
                                }
                            }
                        } else if (s.records.isEmpty()) {
                            item(key = "empty") { Note(ShareLinksText.EMPTY) }
                        }
                        itemsIndexed(s.records, key = { _, r -> r.id.hex }) { i, r ->
                            LinkRow(
                                r, s.site, now, locale, segmentShape(i, s.records.size), s.busy,
                                onCopy = { ShareClip.copy(context, r.link) },
                                onCancel = { cancelling = r },
                                onRemove = { removing = r },
                            )
                        }
                        if (s.busy) {
                            item(key = "busy") {
                                Column(Modifier.fillMaxWidth().padding(top = Spacing.s)) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    TextButton(onClick = model::stop, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareLinksText.STOP)) }
                                }
                            }
                        }
                        s.message?.let { m -> item(key = "message") { Note(m, live = true) } }
                        if (s.site?.serviceReady == true) {
                            item(key = "cancel-all") {
                                OutlinedButton(
                                    onClick = { cancellingAll = true },
                                    enabled = !s.busy,
                                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.sm).heightIn(min = Spacing.touchTarget),
                                ) { Text(dotCase(ShareLinksText.CANCEL_ALL)) }
                            }
                        }
                        item(key = "forward") { Note(ShareLinksText.FORWARD) }
                    }
                }
            }
        }
    }

    removing?.let { r ->
        Ask(
            title = ShareLinksText.REMOVE_TITLE,
            body = ShareLinksText.removeQuestion(r, now, ZoneId.systemDefault(), locale),
            confirm = ShareLinksText.REMOVE,
            onConfirm = { model.remove(r.id) },
            onDismiss = { removing = null },
        )
    }
    cancelling?.let { r ->
        Ask(ShareLinksText.CANCEL_ONE_TITLE, ShareLinksText.CANCEL_ONE_BODY, ShareLinksText.CANCEL_LINK, onConfirm = { model.cancel(r.id) }, onDismiss = { cancelling = null })
    }
    if (cancellingAll && ready != null) {
        Ask(
            title = ShareLinksText.CANCEL_ALL_TITLE,
            body = ShareLinksText.cancelAllQuestion(ShareLinksModel.liveThrough(ready.records, ready.site?.host, now)),
            confirm = ShareLinksText.CANCEL_ALL,
            onConfirm = model::cancelAll,
            onDismiss = { cancellingAll = false },
        )
    }
    if (startingOver) {
        Ask(ShareLinksText.START_OVER_TITLE, ShareLinksText.START_OVER_BODY, ShareLinksText.START_OVER, onConfirm = model::startOver, onDismiss = { startingOver = false })
    }
}

/** One link: its words are one stop for TalkBack, then its buttons, each at least 48 dp tall. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkRow(
    r: ShareRecord,
    site: SiteFacts?,
    now: Long,
    locale: Locale,
    shape: Shape,
    busy: Boolean,
    onCopy: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val live = r.state(now) == ShareState.LIVE
    val why = ShareLinksText.cannotCancel(r, site, now, zone, locale)
    RowSurface(shape) {
        Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)) {
            Column(Modifier.clearAndSetSemantics { contentDescription = ShareLinksText.row(r, now, zone, locale) + (why?.let { " $it" } ?: "") }) {
                Text(ShareWords.kinds(r.photos, r.videos), style = MaterialTheme.typography.bodyLarge)
                Text(
                    "${ShareLinksText.state(r.state(now))}. ${ShareLinksText.made(r, now, zone, locale)}. ${ShareLinksText.ends(r, now, zone, locale)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                why?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                // Each button names its row, so moving by controls says which link it acts on.
                val which = ShareLinksText.buttonOf(r, now, zone, locale)
                fun tall(label: String) = Modifier.heightIn(min = Spacing.touchTarget).semantics { contentDescription = "$label, $which" }
                if (live) TextButton(onClick = onCopy, modifier = tall(ShareLinksText.COPY)) { Text(dotCase(ShareLinksText.COPY)) }
                if (ShareLinksText.canCancel(r, site, now)) TextButton(onClick = onCancel, enabled = !busy, modifier = tall(ShareLinksText.CANCEL_LINK)) { Text(dotCase(ShareLinksText.CANCEL_LINK)) }
                TextButton(onClick = onRemove, enabled = !busy, modifier = tall(ShareLinksText.REMOVE)) { Text(dotCase(ShareLinksText.REMOVE)) }
            }
        }
    }
}

@Composable
private fun Ask(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(dotCase(confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase(ShareLinksText.KEEP)) } },
    )
}

@Composable
private fun Note(text: String, live: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = Spacing.xs, vertical = Spacing.s)
            .then(if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
    )
}

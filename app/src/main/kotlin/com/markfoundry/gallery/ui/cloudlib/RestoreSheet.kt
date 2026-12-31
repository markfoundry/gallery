package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal
import com.markfoundry.gallery.backup.cloud.restore.PhoneRestoreQueue
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreOpen
import com.markfoundry.gallery.backup.cloud.restore.RestoreWiring
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.Switch
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.freeup.DetailsRow
import com.markfoundry.gallery.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One reason Restore is off, and whether the sheet offers to stop what is in the way (a running backup). */
data class SheetRefusal(val text: String, val canStop: Boolean)

/**
 * What the restore sheet says for a [RestoreCheck] (design 1 C): the title with the sizes, the few [facts] that decide the tap, every refusal with
 * the button off, and (only when Restore can start) the mobile data switch with the rule about the network. The longer promises (where the files
 * go, what is left out, that nothing changes) are [details], behind one row.
 */
data class RestoreSheetPage(
    val title: String,
    val facts: List<String>,
    val refusals: List<SheetRefusal>,
    /** The label of the mobile data switch, or null when there is nothing to restore (no switch). */
    val mobileData: String?,
    val footnotes: List<String>,
    val canRestore: Boolean,
    val details: List<String> = emptyList(),
) {
    companion object {
        fun of(check: RestoreCheck, locale: Locale = Locale.getDefault()): RestoreSheetPage {
            val refusals = check.refusals.map { SheetRefusal(RestoreText.refusal(it, check, locale), canStop = it == RestoreRefusal.BACKUP_RUNNING) }
            if (check.count == 0) return RestoreSheetPage(RestoreText.RESTORE, listOf(RestoreText.NOTHING), refusals, null, emptyList(), canRestore = false)
            val title = RestoreText.title(check.photos, check.videos, check.bytes, locale)
            if (check.alreadyHere >= check.count) return RestoreSheetPage(title, listOf(RestoreText.ALL_HERE), refusals, null, emptyList(), canRestore = false)
            val facts = buildList {
                add(RestoreText.IN_SHORT)
                if (check.alreadyHere > 0) add(RestoreText.alreadyHereOfChosen(check.alreadyHere, locale))
                // The room line is the refusal itself when there is not enough.
                if (RestoreRefusal.NO_ROOM !in check.refusals) add(RestoreText.needs(check.bytes, check.freeBytes, locale))
            }
            val go = check.allowed
            val details = listOfNotNull(RestoreText.WHERE, RestoreText.LEFT_OUT, RestoreText.NOTHING_REPLACED, RestoreText.KEEP_OPEN.takeIf { go })
            return RestoreSheetPage(title, facts, refusals, if (go) RestoreText.mobileData(check.bytes, locale) else null, if (go) listOf(RestoreText.NETWORK_RULE) else emptyList(), go, details)
        }
    }
}

/**
 * What the sheet asks at Restore on the phone's own queue, after the network ([RestoreQueue.networkNow]) and before anything is queued: whether the
 * destination opens as the run will open it (`RestoreScheduler.begin` would otherwise give up with no word on screen). The words come from
 * [RestoreText]; null: go on.
 */
class RestoreBeginCheck(private val context: Context) {
    suspend fun cannotBegin(): String? = withContext(Dispatchers.IO) {
        val session = Job()
        try {
            val opened = RestoreWiring.open(context.applicationContext, CoroutineScope(session + Dispatchers.IO)) { DeviceLink.now(context) }
            (opened as? RestoreOpen.Cannot)?.let { RestoreText.cannotBegin(it.why) }
        } finally {
            // Closes the session: its keys are wiped at once.
            session.cancel()
        }
    }

    companion object {
        /** Only the phone's queue is asked; a demo or a test queue answers for itself. */
        fun of(context: Context, restore: RestoreQueue): RestoreBeginCheck? = if (restore is PhoneRestoreQueue) RestoreBeginCheck(context.applicationContext) else null
    }
}

/**
 * The restore sheet (design 1 C) for the object [ids] the user chose: the facts scroll, Restore and Cancel stay in reach, and the mobile data switch is
 * off each time it opens. Restore first asks the network and the destination ([RestoreBeginCheck]): when either says no, the words stay in the sheet
 * and nothing is queued. Otherwise it queues the ids and closes the sheet; when the queue refuses it now (a backup began meanwhile) the sheet reads
 * the facts again and says why. [onStopBackup] is the Stop of "A backup is going".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestoreSheet(restore: RestoreQueue, ids: List<String>, onDismiss: () -> Unit, onStopBackup: () -> Unit, onStarted: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val beginCheck = remember(restore) { RestoreBeginCheck.of(context, restore) }
    var again by remember { mutableIntStateOf(0) }
    var mobileData by remember(ids) { mutableStateOf(false) }
    // Why the last tap on Restore queued nothing (the network, the destination), until the next tap.
    var notStarted by remember(ids) { mutableStateOf<String?>(null) }
    var starting by remember(ids) { mutableStateOf(false) }
    val page by produceState<RestoreSheetPage?>(null, ids, again) { value = RestoreSheetPage.of(restore.check(ids), locale) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            val p = page
            DotHeading(p?.title ?: RestoreText.RESTORE, style = MaterialTheme.typography.titleLarge, maxLines = Int.MAX_VALUE)
            // The facts scroll (several lines at a large font); the buttons stay in reach.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (p == null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        CircularProgressIndicator()
                        Text(RestoreText.CHECKING, style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    for (fact in p.facts) Text(fact, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (refusal in p.refusals) {
                        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                            Text(refusal.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                            if (refusal.canStop) {
                                TextButton(
                                    onClick = {
                                        onStopBackup()
                                        again++
                                    },
                                    modifier = Modifier.heightIn(min = Spacing.touchTarget),
                                ) { Text(dotCase(RestoreText.STOP)) }
                            }
                        }
                    }
                    p.mobileData?.let { label ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = Spacing.touchTarget)
                                .toggleable(mobileData, role = Role.Switch, onValueChange = { mobileData = it }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                        ) {
                            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Switch(checked = mobileData, onCheckedChange = null)
                        }
                    }
                    for (note in p.footnotes) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (p.details.isNotEmpty()) DetailsRow(RestoreText.MORE_DETAILS, p.details)
                }
            }
            // Outside the scrolled facts, beside the button: at a large font the end of the facts is off screen, and the tap must show its answer.
            notStarted?.let { why ->
                Text(
                    why,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = Spacing.sm).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Button(
                onClick = {
                    starting = true
                    scope.launch {
                        val why = RestoreText.network(restore.networkNow(mobileData), atStart = true) ?: beginCheck?.cannotBegin()
                        starting = false
                        notStarted = why
                        if (why == null) {
                            if (restore.start(ids, mobileData)) onStarted() else again++
                        }
                    }
                },
                enabled = page?.canRestore == true && !starting,
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.l).heightIn(min = Spacing.touchTarget),
            ) { Text(dotCase(RestoreText.RESTORE)) }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget)) { Text(dotCase(RestoreText.CANCEL)) }
        }
    }
}

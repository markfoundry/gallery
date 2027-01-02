package com.markfoundry.gallery.ui.cloudlib

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteFacts
import com.markfoundry.gallery.backup.cloud.removal.CloudDeletes
import com.markfoundry.gallery.backup.cloud.removal.DeleteAsked
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.backup.cloud.removal.HeldItem
import com.markfoundry.gallery.backup.cloud.removal.HeldList
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.freeup.DetailsRow
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The card of what waits to be deleted and what the last run did: one quiet banner, at most two buttons. Nothing when there is nothing to say. */
@Composable
fun DeleteCard(deletes: CloudDeletes, onShow: () -> Unit, modifier: Modifier = Modifier) {
    val state by deletes.state.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val cannotErase by rememberCannotErase(state)
    val page = DeleteCardPage.of(state, locale, cannotErase) ?: return
    // What a Cancel could not take back, and why (a run had started on it, or the requests could not be opened): said with the card until
    // it is the card of a result. Not tied to the counts: the Cancel itself changes them.
    var said by remember(page.isResult) { mutableStateOf<String?>(null) }
    val actions = when {
        page.isResult -> listOf(BannerAction(DeleteText.SHOW, onShow), BannerAction(DeleteText.OK) { deletes.dismissResult() })
        page.canCancel -> listOf(BannerAction(DeleteText.CANCEL) { scope.launch { said = DeleteText.cancelSaid(deletes.cancel()) } })
        else -> emptyList()
    }
    Banner(listOfNotNull(page.text, said).joinToString(" "), modifier = modifier, tone = page.tone, actions = actions, live = true)
}

/**
 * Whether an earlier run found that the key in use can only hide ([CloudDeleteFacts.cannotErase]), read off the main thread and again when [key]
 * changes: the sheet and the card then promise no erasure. False until it is read.
 */
@Composable
private fun rememberCannotErase(key: Any?): State<Boolean> {
    val app = LocalContext.current.applicationContext
    return produceState(false, key) { value = withContext(Dispatchers.IO) { CloudDeleteFacts.cannotErase(app) } }
}

/**
 * The tap of a red button, in one piece: [ask] saves the request and [then] is told its answer **also when the sheet is closed meanwhile** (a
 * Back press ends the sheet's coroutines, not the save that has begun). Otherwise a request could be saved with nobody told: the selection
 * would stay as it was and the sheet would never have said what happened.
 */
internal suspend fun <T> askedInOnePiece(ask: suspend () -> T, then: (T) -> Unit) = withContext(NonCancellable) { then(ask()) }

/**
 * One request of the list of deleted items at a time, each in one piece ([askedInOnePiece]): a second tap while the first is being saved asks
 * nothing (it would be refused, the first having queued the item, and would say "could not be done" over a request that was saved), and a
 * sheet closed meanwhile does not cut the save from its answer.
 */
internal class OneAsk {
    var busy by mutableStateOf(false)
        private set

    /** False, and nothing asked, while an earlier tap is still being answered. */
    suspend fun <T> ask(ask: suspend () -> T, then: (T) -> Unit): Boolean {
        if (busy) return false
        busy = true
        try {
            askedInOnePiece(ask, then)
        } finally {
            busy = false
        }
        return true
    }
}

/** The count typed before a red button works: digits only, the number keyboard. */
@Composable
private fun TypedCount(label: String, typed: String, onTyped: (String) -> Unit) {
    OutlinedTextField(
        value = typed,
        onValueChange = { v -> onTyped(v.filter(Char::isDigit).take(9)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth().padding(top = Spacing.m),
    )
}

/** The one filled button of a step that deletes: red, off until [enabled]. */
@Composable
private fun RedButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError),
        modifier = Modifier.fillMaxWidth().padding(top = Spacing.m).heightIn(min = Spacing.touchTarget),
    ) { Text(dotCase(label)) }
}

@Composable
private fun Said(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(top = Spacing.sm).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * The confirm sheet of "Delete from cloud" for the chosen [items] (the rows as the library showed them): how many and how much, what leaves,
 * what stays on this phone, the hold and what is permanent after it. The red button works only once the count is typed, and then saves the
 * request on this phone ([CloudDeletes.delete] with exactly the items shown); nothing is sent from here. When it cannot be saved the words stay
 * in the sheet. [onAsked]: the request was saved. The sheet cannot be left between the tap and its answer. [askCount] off: the viewer's Delete of
 * the one item on screen, a plain Confirm or Cancel; with any other number of items the count is typed all the same.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteSheet(deletes: CloudDeletes, items: List<DeleteItem>, librarySize: Int, onDismiss: () -> Unit, onAsked: () -> Unit, askCount: Boolean = true) {
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val firstDelete by produceState(false, deletes) { value = deletes.firstDelete() }
    val cannotErase by rememberCannotErase(deletes)
    val page = remember(items, librarySize, firstDelete, cannotErase, locale) { DeleteSheetPage.of(items, librarySize, firstDelete, cannotErase, locale = locale, askCount = askCount) }
    var typed by remember(items) { mutableStateOf("") }
    var refused by remember(items) { mutableStateOf<String?>(null) }
    // While the request is being saved the sheet stays: Back, a swipe and Cancel wait for the answer, so the sheet is never gone with a
    // request saved behind it. Held as a state the sheet's own rule reads, so that rule is one lambda for the life of the sheet.
    val asking = remember(items) { mutableStateOf(false) }
    val mayLeave = remember(asking) { { _: SheetValue -> !asking.value } }
    val leave = { if (!asking.value) onDismiss() }
    ModalBottomSheet(onDismissRequest = leave, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = mayLeave)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            DotHeading(page.title, style = MaterialTheme.typography.titleLarge, maxLines = Int.MAX_VALUE)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                for (fact in page.facts) Text(fact, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (warning in page.warnings) Text(warning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                if (page.details.isNotEmpty()) DetailsRow(DeleteText.MORE_DETAILS, page.details)
            }
            if (page.count > 0 && page.asksCount) TypedCount(page.typeLabel, typed) { typed = it }
            refused?.let { Said(it) }
            RedButton(page.button, enabled = page.mayConfirm(typed) && !asking.value) {
                asking.value = true
                scope.launch {
                    askedInOnePiece({ deletes.delete(items) }) { asked ->
                        asking.value = false
                        if (asked is DeleteAsked.Refused) refused = DeleteText.refused(asked, locale) else onAsked()
                    }
                }
            }
            TextButton(onClick = leave, enabled = !asking.value, modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget)) { Text(dotCase(DeleteText.CANCEL)) }
        }
    }
}

/**
 * "Deleted from cloud": the items waiting out their hold, each with what can still be done for it (Put back, Erase now, Back up again), and
 * Erase all now. An erase is asked in a second step of the same sheet, with the typed count. Every tap saves a request on this phone and says
 * so; nothing is sent from here. No thumbnail is drawn: the list of a deleted item no longer says whether it was in a private folder.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HeldSheet(deletes: CloudDeletes, onDismiss: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var again by remember { mutableIntStateOf(0) }
    val list by produceState<HeldList?>(null, deletes, again) { value = deletes.held() }
    val state by deletes.state.collectAsStateWithLifecycle()
    // The items an erase is being confirmed for (the second step), exactly as the list showed them.
    var erasing by remember { mutableStateOf<List<HeldItem>?>(null) }
    var typed by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<String?>(null) }
    // Every tap here saves through this: one at a time, and never cut from its answer by a closed sheet.
    val one = remember { OneAsk() }
    val answer: (DeleteAsked, String) -> Unit = { asked, ok ->
        said = DeleteText.asked(asked, ok, locale)
        again++
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            val known = list
            val chosen = erasing
            if (chosen != null && known != null) {
                val page = remember(chosen, known.cannotErase, locale) { ErasePage.of(chosen, known.cannotErase, locale) }
                DotHeading(page.title, style = MaterialTheme.typography.titleLarge, maxLines = Int.MAX_VALUE)
                for (line in page.lines) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = Spacing.sm))
                TypedCount(page.typeLabel, typed) { typed = it }
                RedButton(page.button, enabled = page.mayConfirm(typed) && !one.busy) {
                    erasing = null
                    typed = ""
                    scope.launch { one.ask({ deletes.eraseNow(chosen) }) { answer(it, DeleteText.askedErase(chosen.size, locale)) } }
                }
                TextButton(
                    onClick = {
                        erasing = null
                        typed = ""
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase(DeleteText.CANCEL)) }
                return@Column
            }
            DotHeading(DeleteText.HELD_TITLE, style = MaterialTheme.typography.titleLarge, maxLines = Int.MAX_VALUE)
            if (known == null) {
                Row(Modifier.padding(top = Spacing.sm), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    CircularProgressIndicator()
                    Text(DeleteText.LOADING, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                val now = remember(known) { System.currentTimeMillis() }
                val page = remember(known, now, state, locale) { HeldPage.of(known, now, state, locale = locale) }
                Text(page.message ?: page.top, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.sm))
                page.banner?.let { Banner(it, modifier = Modifier.padding(top = Spacing.sm), tone = BannerTone.WARNING) }
                said?.let { Said(it) }
                LazyColumn(Modifier.weight(1f, fill = false).padding(top = Spacing.sm)) {
                    items(page.rows, key = { it.item.id }) { row ->
                        HeldRowView(
                            row,
                            enabled = !one.busy,
                            onPutBack = { scope.launch { one.ask({ deletes.putBack(listOf(row.item)) }) { answer(it, DeleteText.askedPutBack(1, locale)) } } },
                            onErase = { erasing = listOf(row.item) },
                            onAgain = {
                                scope.launch {
                                    one.ask({ deletes.backUpAgain(row.item) }) { saved ->
                                        said = if (saved) DeleteText.ASKED_AGAIN else DeleteText.NOT_ASKED
                                        again++
                                    }
                                }
                            },
                        )
                    }
                }
                if (page.eraseAll.size > 1) {
                    TextButton(onClick = { erasing = page.eraseAll }, modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget)) {
                        Text(dotCase(DeleteText.ERASE_ALL_NOW), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget)) { Text(dotCase(DeleteText.CLOSE)) }
        }
    }
}

/** One deleted item: what it is and where it is in one spoken line, and its buttons under it (they wrap at a large font). Off while a tap is being saved. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeldRowView(row: HeldRow, enabled: Boolean, onPutBack: () -> Unit, onErase: () -> Unit, onAgain: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).clearAndSetSemantics { contentDescription = row.label },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Icon(if (row.item.isVideo == true) Icons.Outlined.Videocam else Icons.Outlined.Image, contentDescription = null, tint = scheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(row.kind, style = MaterialTheme.typography.bodyLarge)
                row.facts?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            }
        }
        if (row.putBack || row.eraseNow || row.backUpAgain) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.End)) {
                if (row.eraseNow) TextButton(onClick = onErase, enabled = enabled, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(DeleteText.ERASE_NOW), color = scheme.error) }
                if (row.putBack) TextButton(onClick = onPutBack, enabled = enabled, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(DeleteText.PUT_BACK)) }
                if (row.backUpAgain) TextButton(onClick = onAgain, enabled = enabled, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(DeleteText.BACK_UP_AGAIN)) }
            }
        }
    }
}

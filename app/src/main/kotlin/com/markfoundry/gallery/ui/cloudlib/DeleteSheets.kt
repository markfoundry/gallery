package com.markfoundry.gallery.ui.cloudlib

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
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
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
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
fun DeleteSheet(deletes: CloudDeletes, items: List<DeleteItem>, librarySize: Int, onDismiss: () -> Unit, onAsked: () -> Unit, askCount: Boolean = true, pictures: (@Composable () -> Unit)? = null) {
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
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = mayLeave)
    val settled by rememberSettled(sheet)
    ModalBottomSheet(onDismissRequest = leave, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            DotHeading(page.title, style = MaterialTheme.typography.titleLarge, maxLines = Int.MAX_VALUE)
            pictures?.invoke()
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                for (fact in page.facts) Text(fact, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (warning in page.warnings) Text(warning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                if (page.details.isNotEmpty()) DetailsRow(DeleteText.MORE_DETAILS, page.details)
            }
            if (page.count > 0 && page.asksCount) TypedCount(page.typeLabel, typed) { typed = it }
            refused?.let { Said(it) }
            RedButton(page.button, enabled = page.mayConfirm(typed) && (page.asksCount || settled) && !asking.value) {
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
 * The confirm sheet of "Erase now" for [chosen], the items as they were when it was tapped: what is permanent, with their thumbnails ([pictures]).
 * One item is Confirm or Cancel, more are typed. It saves the request on this phone; [onAsked] is told what to say about the answer. The sheet
 * cannot be left between the tap and its answer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EraseSheet(deletes: CloudDeletes, chosen: List<HeldItem>, cannotErase: Boolean, pictures: @Composable () -> Unit, onDismiss: () -> Unit, onAsked: (String) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val page = remember(chosen, cannotErase, locale) { ErasePage.of(chosen, cannotErase, locale) }
    var typed by remember(chosen) { mutableStateOf("") }
    val asking = remember(chosen) { mutableStateOf(false) }
    val mayLeave = remember(asking) { { _: SheetValue -> !asking.value } }
    val leave = { if (!asking.value) onDismiss() }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = mayLeave)
    val settled by rememberSettled(sheet)
    ModalBottomSheet(onDismissRequest = leave, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            DotHeading(page.title, style = MaterialTheme.typography.titleLarge, maxLines = Int.MAX_VALUE)
            pictures()
            for (line in page.lines) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = Spacing.sm))
            if (page.asksCount) TypedCount(page.typeLabel, typed) { typed = it }
            RedButton(page.button, enabled = page.mayConfirm(typed) && (page.asksCount || settled) && !asking.value) {
                asking.value = true
                scope.launch {
                    askedInOnePiece({ deletes.eraseNow(chosen) }) { asked ->
                        asking.value = false
                        onAsked(DeleteText.asked(asked, DeleteText.askedErase(chosen.size, locale), locale))
                    }
                }
            }
            TextButton(onClick = leave, enabled = !asking.value, modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget)) { Text(dotCase(DeleteText.CANCEL)) }
        }
    }
}

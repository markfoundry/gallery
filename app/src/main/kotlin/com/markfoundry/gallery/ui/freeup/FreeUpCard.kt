package com.markfoundry.gallery.ui.freeup

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.freeup.FreeUp
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.FreeUpOffer
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpSummary
import com.markfoundry.gallery.ui.components.ToolCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext

/** What the card needs of the engine: the Choose numbers and the store's counts, both read without touching the drive. */
internal data class CardFacts(val offer: FreeUpOffer?, val summary: FreeUpSummary)

/**
 * The line of the Cleanup card, read for the screen that holds the card and not for the card itself: a list that scrolls the card out
 * and in does not read the whole library again, only a check that starts or ends does. It asks the engine for [FreeUpEngine.offer],
 * [FreeUpEngine.summary] and [FreeUpEngine.checkState] only, never [FreeUpEngine.refusal], so showing it never wakes the drive.
 * [enabled] false reads nothing (no card is shown).
 */
@Composable
internal fun rememberFreeUpCardStatus(enabled: Boolean = true, engine: FreeUpEngine? = null): State<String?> {
    val context = LocalContext.current
    val e = remember(context, engine, enabled) { if (enabled) engine ?: FreeUp.engine(context) else null }
    val check by remember(e) { e?.checkState() ?: emptyFlow() }.collectAsStateWithLifecycle(FreeUpCheckState())
    // Read again when a check starts or ends, not at every step of its progress.
    val facts by produceState<CardFacts?>(null, e, check.active) {
        value = e?.let { withContext(Dispatchers.IO) { CardFacts(it.offer(FreeUpOptions()), it.summary()) } }
    }
    return rememberUpdatedState(
        facts?.let { f ->
            val checking = if (check.active && check.total > 0) check.done to check.total else null
            if ((f.offer?.destination ?: f.summary.destination)?.isBucket == true) {
                BucketText.cardStatus(
                    checking, f.summary.verifiedBytes, f.summary.inTrashBytes, f.offer?.bytes ?: 0L,
                    copyGone = f.summary.copyGone, notLookedAfter = f.summary.notLookedAfter,
                    goneElsewhere = f.summary.goneElsewhere, notLookedElsewhere = f.summary.notLookedElsewhere,
                )
            } else {
                // A bucket's photos in Trash it found gone, or could not look at, are said after a switch to a drive too.
                (if (checking == null) BucketText.trashCardLine(f.summary) else null) ?: FreeUpText.cardStatus(
                    checking = checking,
                    checkedBytes = f.summary.verifiedBytes,
                    inTrashBytes = f.summary.inTrashBytes,
                    offerBytes = f.offer?.bytes ?: 0L,
                    drive = f.offer?.destination?.name ?: f.summary.destination?.name.orEmpty(),
                )
            }
        },
    )
}

/** The Cleanup card (design 2.2): "Free up space" and one line of where things stand ([status], from [rememberFreeUpCardStatus]). */
@Composable
internal fun FreeUpToolCard(onOpen: () -> Unit, status: String?, modifier: Modifier = Modifier) {
    ToolCard(Icons.Outlined.SdStorage, FreeUpText.TITLE, onOpen, modifier.fillMaxWidth().testTag("freeup-card-open-btn"), status = status)
}

/** The card with its own line, for a place that has no screen holding it (the debug harness gives an [engine]). */
@Composable
internal fun FreeUpToolCard(onOpen: () -> Unit, modifier: Modifier = Modifier, engine: FreeUpEngine? = null) {
    val status by rememberFreeUpCardStatus(engine = engine)
    FreeUpToolCard(onOpen, status, modifier)
}

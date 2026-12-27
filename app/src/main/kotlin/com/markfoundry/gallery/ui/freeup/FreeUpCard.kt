package com.markfoundry.gallery.ui.freeup

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import kotlinx.coroutines.withContext

/** What the card needs of the engine: the Choose numbers and the store's counts, both read without touching the drive. */
private data class CardFacts(val offer: FreeUpOffer?, val summary: FreeUpSummary)

/**
 * The Cleanup card (design 2.2): "Free up space" and one line of where things stand. It asks the engine for [FreeUpEngine.offer],
 * [FreeUpEngine.summary] and [FreeUpEngine.checkState] only, never [FreeUpEngine.refusal], so showing it never wakes the drive.
 */
@Composable
internal fun FreeUpToolCard(onOpen: () -> Unit, modifier: Modifier = Modifier, engine: FreeUpEngine? = null) {
    val context = LocalContext.current
    val e = remember(context, engine) { engine ?: FreeUp.engine(context) }
    val check by remember(e) { e.checkState() }.collectAsStateWithLifecycle(FreeUpCheckState())
    // Read again when a check starts or ends, not at every step of its progress.
    val facts by produceState<CardFacts?>(null, e, check.active) {
        value = withContext(Dispatchers.IO) { CardFacts(e.offer(FreeUpOptions()), e.summary()) }
    }
    val f = facts
    val status = if (f == null) {
        null
    } else {
        FreeUpText.cardStatus(
            checking = if (check.active && check.total > 0) check.done to check.total else null,
            checkedBytes = f.summary.verifiedBytes,
            inTrashBytes = f.summary.inTrashBytes,
            offerBytes = f.offer?.bytes ?: 0L,
            drive = f.offer?.destination?.name ?: f.summary.destination?.name.orEmpty(),
        )
    }
    ToolCard(Icons.Outlined.SdStorage, FreeUpText.TITLE, onOpen, modifier.fillMaxWidth().testTag("freeup-card-open-btn"), status = status)
}

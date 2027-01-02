package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.freeup.DetailsRow
import com.markfoundry.gallery.ui.settings.SegmentedChoice
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy
import com.markfoundry.sealedbucket.backup.cloud.library.SavedCopies as SavedCounts
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The words and numbers of "Saved copies" (docs/CLOUD_BACKUP.md 13.9 and 13.10): what the cloud library keeps on this phone of what was opened. */
object SavedCopiesText {
    const val TITLE = "Saved copies"
    const val NONE = "Nothing saved on this phone"
    const val READING = "Reading saved copies"
    const val LIMIT = "Keep at most"

    /** The library that keeps them cannot be loaded, so how many there are is not known: never [NONE]. */
    const val UNUSABLE = "Saved copies cannot be read right now. Restart the app and try again."

    /** Clear's answer when nothing went. */
    const val NOT_CLEARED = "Nothing was cleared. Restart the app and try again."

    /**
     * How long they are kept ([CachePolicy]): 24 hours after the last open, 7 days for what was taken in the last week (photos and videos alike). Nothing
     * runs in the background, so one past its time goes when the app next starts or comes to the front ([ForegroundSweep]), or at a visit or an open.
     */
    const val KEPT = "Kept encrypted for 24 hours after you last opened them (7 days for photos and videos taken in the last week), and removed by the next time you open the app after that."

    /** The one line the sheet shows of [KEPT]; the whole sentence is behind [KEPT_DETAILS]. */
    const val KEPT_SHORT = "Kept for 24 hours after you last open them, 7 days for recent ones."
    const val KEPT_DETAILS = "How long they are kept"

    /** "3 items, 1.2 MB saved on this phone"; [NONE] when nothing is. */
    fun summary(saved: SavedCounts, locale: Locale = Locale.getDefault()): String =
        if (saved.items <= 0) NONE else "${saved.items} ${if (saved.items == 1) "item" else "items"}, ${SizeFormat.bytes(saved.bytes, locale)} saved on this phone"

    /** The line under "Saved copies": [summary] once the counts are read ([now]), [READING] until then, never empty (TalkBack reads it as it changes). */
    fun line(now: SavedCopiesNow?, locale: Locale = Locale.getDefault()): String = when {
        now == null -> READING
        now.saved == null -> UNUSABLE
        else -> summary(now.saved, locale)
    }

    /**
     * A cap of [CachePolicy.CAP_CHOICES] as the owner chooses it, in the decimal units of every size the app shows: "2 GB" for a whole number of
     * gigabytes, else as any size is written ([SizeFormat]). Made from the engine's own choices, never written out here.
     */
    fun capLabel(bytes: Long, locale: Locale = Locale.getDefault()): String =
        if (bytes > 0 && bytes % CachePolicy.GB == 0L) "${bytes / CachePolicy.GB} GB" else SizeFormat.bytes(bytes, locale)

    fun capLabels(locale: Locale = Locale.getDefault()): List<String> = CachePolicy.CAP_CHOICES.map { capLabel(it, locale) }
}

/** What "Saved copies" shows: the counts (null: not known) and the cap, read off the main thread. */
data class SavedCopiesNow(val saved: SavedCounts?, val capBytes: Long)

object SavedCopies {
    /** The counts of the destination set up now (another key's copies are not counted and go) and the cap. Blocking. */
    fun now(context: Context): SavedCopiesNow {
        val app = context.applicationContext
        return SavedCopiesNow(CloudCaches.savedCopies(app), CloudCaches.capBytes(app))
    }

    /**
     * "Clear saved copies" with no visit of the library (the Back up page): the saved list, the saved thumbnails and the copies of what was opened go,
     * as the library's own Clear does. False: nothing went ([SavedCopiesText.NOT_CLEARED]). Blocking: off the main thread.
     */
    fun clearAll(context: Context): Boolean = CloudSession.phoneRepository(context).clearSaved()
}

/** The counts and the cap, read off the main thread again whenever [version] changes; null until read. */
@Composable
fun rememberSavedCopies(version: Any): SavedCopiesNow? {
    val context = LocalContext.current
    val now by produceState<SavedCopiesNow?>(null, version) { value = withContext(Dispatchers.IO) { SavedCopies.now(context.applicationContext) } }
    return now
}

/**
 * "Saved copies" (docs/CLOUD_BACKUP.md 13.9), from the Back up page and from the Cloud library's menu: what is saved on this phone, how long it is
 * kept, the cap (1, 2, 5 or 10 GB; a new one sweeps at once) and "Clear saved copies", which asks first in the caller's own words ([onClear]), and
 * is off with its reason ([clearOff]) while a restore reads the saved list. Every read and write is off the main thread.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedCopiesSheet(clearOff: String?, onClear: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val now = rememberSavedCopies(version)
    val dot = LocalUiStyle.current.isDot
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenMargin)
                .padding(bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            if (dot) DotHeading(SavedCopiesText.TITLE) else Text(SavedCopiesText.TITLE, style = MaterialTheme.typography.titleLarge)
            Text(
                SavedCopiesText.line(now, locale),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(SavedCopiesText.KEPT_SHORT, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DetailsRow(SavedCopiesText.KEPT_DETAILS, listOf(SavedCopiesText.KEPT))
            Text(dotCase(SavedCopiesText.LIMIT), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SegmentedChoice(
                labels = SavedCopiesText.capLabels(locale),
                selected = CachePolicy.CAP_CHOICES.indexOf(now?.capBytes ?: CachePolicy.DEFAULT_CAP),
                onSelect = { i ->
                    val cap = CachePolicy.CAP_CHOICES[i]
                    scope.launch {
                        // A smaller cap sweeps what is over it at once: the counts are read again after.
                        withContext(Dispatchers.IO) { CloudCaches.setCapBytes(context.applicationContext, cap) }
                        version++
                    }
                },
                enabled = now != null,
                description = SavedCopiesText.LIMIT,
            )
            // It removes something, so it is outlined in the error colour, not filled; it asks before it does.
            OutlinedButton(
                onClick = onClear,
                enabled = clearOff == null,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget),
            ) { Text(dotCase(CloudLibraryText.CLEAR_SAVED)) }
            // The reason is read at full secondary contrast: a disabled button's own words are dimmed.
            if (clearOff != null) Text(clearOff, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

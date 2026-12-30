package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.markfoundry.gallery.actions.ShareOut
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.sealedbucket.backup.cloud.library.CloudLibrary
import java.io.File

/** The phone's side of a Send over the visit's [library]: the cache, the network now, the list's names and the phone's own files. */
fun phoneSendParts(context: Context, library: CloudLibrary, stripLocation: Boolean): SendPhone {
    val app = context.applicationContext
    return object : SendPhone {
        override val shareDir = File(app.cacheDir, CloudSendFiles.SHARE_DIR)
        override val workDir = File(app.cacheDir, CloudSendFiles.WORK_DIR)
        override val stripLocation = stripLocation

        override fun freeBytes(): Long = app.cacheDir.usableSpace

        override fun nowMs(): Long = System.currentTimeMillis()

        override suspend fun nameOf(id: String): SendName? = library.details(id)?.let { SendName(it.name, it.mime) }

        // The original bytes, as a share from Photos reads them: the location stays unless "Remove location when sharing" takes it out below.
        override fun copyPhone(uri: String, to: File): Boolean =
            app.contentResolver.openInputStream(ShareOut.readUri(app, Uri.parse(uri)))?.use { input -> to.outputStream().use { input.copyTo(it, COPY_BUFFER) } } != null

        override fun platformSaysNoLocation(file: File, isVideo: Boolean): Boolean = ShareOut.platformSaysNoLocation(file, isVideo)
    }
}

private const val COPY_BUFFER = 256 * 1024
private const val TAG = "CloudSend"

/** Android's share sheet over the copies of a send that is ready. False when no sheet could open. */
internal fun openSendSheet(context: Context, ready: SendStep.Ready): Boolean = runCatching {
    val uris = ready.files.map { ShareOut.uriOf(context, it.file) }
    context.startActivity(ShareOut.chooser(context, uris, CloudSendFiles.mimeOf(ready.files), ready.note))
}.onFailure { Log.w(TAG, "send: no share sheet") }.isSuccess

/**
 * "Send" (docs/CLOUD_SEND.md) for [choice] of the Cloud library: the steps of [CloudSendModel] in plain words. Checking, the mobile data question
 * (once), the progress with Cancel, then Android's share sheet, or one plain sentence. Closing the sheet by any way is Cancel: the fetch stops and
 * what was written goes. The screen stays on while copies are made (a visit's reader closes when the screen goes off).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudSendSheet(library: CloudLibrary, choice: SendChoice, stripLocation: Boolean, onDismiss: () -> Unit, onSent: () -> Unit = {}) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val model = remember(library, choice) { CloudSendModel(library.originals, phoneSendParts(context, library, stripLocation), choice, scope) }
    LaunchedEffect(model) { model.start() }
    val step by model.step.collectAsStateWithLifecycle()
    val close = {
        model.cancel()
        onDismiss()
    }
    // The screen under the sheet went away with the copies not handed over: the same as Cancel (after a hand-over it changes nothing they need).
    DisposableEffect(model) { onDispose { model.left() } }
    // The app left the screen (Home, another app, the screen off): the send stops and its copies go, unless the share sheet has them already.
    // A page that was shown is covered again by the time the app is back, so nothing made meanwhile may be offered then.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.left() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(step) {
        if (step !is SendStep.Ready) return@LaunchedEffect
        // Only from a resumed activity: one that is paused on its way out (the step is still collected until it stops) waits here, and when
        // the pause ends in a stop the model has ended the send by the time this runs, so there is nothing to hand over. The model is asked at
        // that moment, not the step drawn.
        lifecycle.withResumed {
            val ready = model.handOver() ?: return@withResumed
            if (openSendSheet(context, ready)) {
                // A toast shows over the share sheet, where the sheet's own words would be hidden.
                val said = listOfNotNull(ready.note, choice.privateLeftOut.takeIf { it > 0 }?.let(CloudSendText::privateLeftOut))
                if (said.isNotEmpty()) Toast.makeText(context, said.joinToString(". "), Toast.LENGTH_LONG).show()
                onSent()
                onDismiss()
            } else {
                model.notTaken()
            }
        }
    }
    val working = step is SendStep.Getting
    if (working) {
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }
    ModalBottomSheet(onDismissRequest = close) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin).padding(bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Text(CloudSendText.title(choice), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            when (val s = step) {
                SendStep.Checking, is SendStep.Ready, SendStep.Cancelled -> {
                    Text(CloudSendText.CHECKING, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = close, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text(dotCase(CloudSendText.CANCEL)) }
                }
                is SendStep.AskMobileData -> {
                    Text(CloudSendText.askMobileData(s.bytes, locale), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = close, modifier = Modifier.weight(1f).heightIn(min = Spacing.touchTarget)) { Text(dotCase(CloudSendText.CANCEL)) }
                        Button(onClick = model::sendOnMobileData, modifier = Modifier.weight(1f).heightIn(min = Spacing.touchTarget)) { Text(dotCase(CloudSendText.SEND_ANYWAY)) }
                    }
                }
                is SendStep.Getting -> {
                    val spoken = CloudSendText.gettingSpoken(s)
                    // Said once per item, not at every tick: the words TalkBack hears change with the item, and the bar carries the percent.
                    Text(
                        CloudSendText.getting(s, locale),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.semantics {
                            contentDescription = spoken
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    LinearProgressIndicator(progress = { CloudSendText.fraction(s) }, modifier = Modifier.fillMaxWidth())
                    Text(CloudSendText.KEEP_OPEN, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = close, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text(dotCase(CloudSendText.CANCEL)) }
                }
                is SendStep.Said -> {
                    Text(s.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(CloudSendText.CLOSE)) }
                }
            }
        }
    }
}

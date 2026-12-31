package com.markfoundry.gallery.ui.cloudlib

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.cloud.ShareStores
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.settings.SegmentedChoice
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.library.ShareMaker
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The phone's parts of the share sheet over a visit ([maker]): the saved share site of the destination set up now, its service, and the private folders. */
fun phoneShareParts(context: Context, maker: ShareMaker): ShareSheetParts {
    val app = context.applicationContext
    val folders = PrivateFoldersStore.of(app)
    return ShareSheetParts(
        maker,
        site = {
            withContext(Dispatchers.IO) {
                ShareStores.links(app).site()?.let { s -> SiteNow(s.viewer, s.serviceReady).also { s.wipe() } }
            }
        },
        registrar = { ShareStores.links(app).service() },
        isPrivate = { e: CloudEntry -> e.privateFolder || folders.flow.value.isMarked(e.folder) },
    )
}

/**
 * A link on the clipboard and in Android's own share sheet (sealed-bucket/spec/WEB_SHARING.md section 7). The clip is marked sensitive, so Android hides it from the
 * clipboard preview and keyboard suggestions ([ClipDescription.EXTRA_IS_SENSITIVE] from Android 13, its compat name before; minSdk 30). It is not cleared
 * later: a link is made to be pasted. Share hands the text to the system's sheet: the OS passes it on, the app makes no connection.
 */
internal object ShareClip {
    /** The extra's name before Android 13, which the system reads from 13 on and earlier versions ignore. */
    const val COMPAT_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    fun sensitiveKey(sdk: Int = Build.VERSION.SDK_INT): String = if (sdk >= Build.VERSION_CODES.TIRAMISU) ClipDescription.EXTRA_IS_SENSITIVE else COMPAT_SENSITIVE

    fun copy(context: Context, text: String) {
        val clip = ClipData.newPlainText(ShareWords.TITLE, text)
        clip.description.extras = PersistableBundle().apply { putBoolean(sensitiveKey(), true) }
        context.applicationContext.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        // Android 13 and later show their own confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, ShareWords.COPIED, Toast.LENGTH_SHORT).show()
    }

    fun send(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, null))
    }
}

/**
 * "Share link" (sealed-bucket/spec/WEB_SHARING.md section 7) over the chosen [ids] of the Cloud library: the steps of [ShareSheetModel] in plain words. The sheet is a
 * secure window (no screenshot, a blank Recents card): the link it shows carries the keys of what it shares. [onOpenBackup]: "set up your share site".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(parts: ShareSheetParts, ids: List<String>, onDismiss: () -> Unit, onOpenBackup: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val scope = rememberCoroutineScope()
    val model = remember(parts, ids) { ShareSheetModel(parts, ids, scope) }
    LaunchedEffect(model) { model.start() }
    DisposableEffect(model) { onDispose { model.close() } }
    val step by model.step.collectAsStateWithLifecycle()
    val form by model.form.collectAsStateWithLifecycle()
    val close = {
        model.close()
        onDismiss()
    }
    ModalBottomSheet(onDismissRequest = close, properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin).padding(bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Text(ShareWords.TITLE, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            when (val s = step) {
                SheetStep.Reading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                SheetStep.NoSite -> {
                    Text(ShareWords.NO_SITE_TITLE, style = MaterialTheme.typography.titleMedium)
                    Text(ShareWords.NO_SITE_BODY, style = MaterialTheme.typography.bodyMedium)
                    Buttons(ShareWords.CLOSE to close, ShareWords.OPEN_BACKUP to {
                        close()
                        onOpenBackup()
                    })
                }
                SheetStep.NoSession -> Said(ShareWords.NO_SESSION, close)
                SheetStep.NoneInBucket -> Said(ShareWords.NONE_IN_BUCKET, close)
                is SheetStep.TooMany -> Said(ShareWords.tooMany(s.count, com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest.MAX_ITEMS), close)
                is SheetStep.AskPrivate -> {
                    Text(ShareWords.privateAsk(s.privateCount, s.total), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Buttons(ShareWords.CANCEL to close, ShareWords.privateConfirm(s.privateCount) to model::confirmPrivate)
                }
                is SheetStep.Choose -> Choose(model, s, form, locale)
                is SheetStep.Working -> {
                    Text(ShareWords.working(s.done, s.total), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator(progress = { if (s.total == 0) 0f else s.done.toFloat() / s.total }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = model::stop, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareWords.STOP)) }
                }
                is SheetStep.Made -> {
                    Text(ShareWords.MADE, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Text(s.link, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(ShareWords.endLine(s.endMs, System.currentTimeMillis(), locale = locale), style = MaterialTheme.typography.bodyMedium)
                    Text(ShareWords.WHO_GETS, style = MaterialTheme.typography.bodyMedium)
                    Text(ShareWords.FORWARD, style = MaterialTheme.typography.bodyMedium)
                    Text(if (s.tier == ShareTier.PRESIGNED) ShareWords.TIER_ONE else ShareWords.TIER_TWO, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!s.listed) Text(ShareWords.NOT_LISTED, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    // Copying the link is the job here, so Copy is the filled one.
                    Buttons(ShareWords.SHARE to { ShareClip.send(context, s.link) }, ShareWords.COPY to { ShareClip.copy(context, s.link) })
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareWords.CLOSE)) }
                }
                is SheetStep.Failed -> {
                    Text(s.message, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (s.metered) Button(onClick = model::useMobileData, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareWords.USE_MOBILE_DATA)) }
                    // One filled button: beside "Use mobile data", Try again is outlined.
                    Buttons(ShareWords.CLOSE to close, ShareWords.TRY_AGAIN to model::again, mainFilled = !s.metered)
                }
                is SheetStep.Offer -> {
                    Text(ShareWords.fallBackOffer(s.why, s.endMs, System.currentTimeMillis(), locale = locale), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    // What a tier 1 link shows whoever opens it is said before the tap that makes one (WEB_SHARING.md section 4).
                    Text(ShareWords.TIER_ONE, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Buttons(ShareWords.CANCEL to close, ShareWords.FALL_BACK to { model.fallBack() })
                }
            }
        }
    }
}

/** The choices, the two lines, the title and Create link. */
@Composable
private fun Choose(model: ShareSheetModel, s: SheetStep.Choose, form: SheetForm, locale: java.util.Locale) {
    val choices = ShareSheetModel.choices(s.tier)
    val labels = choices.map { if (it is ExpiryChoice.Fixed) ShareWords.choiceLabel(it.fixed) else ShareWords.CUSTOM }
    val (expiry, problem) = ShareSheetModel.expiryOf(form, s.tier)
    Text(ShareWords.what(s.photos, s.videos), style = MaterialTheme.typography.bodyLarge)
    Text(dotCase(ShareWords.WORKS_FOR), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SegmentedChoice(labels = labels, selected = choices.indexOf(form.choice).coerceAtLeast(0), onSelect = { i -> model.edit { it.copy(choice = choices[i]) } }, description = ShareWords.WORKS_FOR)
    if (form.choice == ExpiryChoice.Custom) {
        OutlinedTextField(
            value = form.number,
            onValueChange = { v -> model.edit { it.copy(number = v.filter(Char::isDigit).take(6)) } },
            label = { Text(ShareWords.HOW_MANY) },
            supportingText = { Text(ShareWords.customBounds(s.tier)) },
            singleLine = true,
            isError = problem != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        SegmentedChoice(
            labels = listOf(ShareWords.HOURS, ShareWords.DAYS),
            selected = form.unit.ordinal,
            onSelect = { i -> model.edit { it.copy(unit = CustomUnit.entries[i]) } },
            description = ShareWords.CUSTOM,
        )
    }
    // The exact end, or why there is none, said again when it changes.
    Text(
        problem ?: ShareWords.endLine(expiry?.endMs(System.currentTimeMillis()) ?: 0L, System.currentTimeMillis(), locale = locale),
        style = MaterialTheme.typography.bodyMedium,
        color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Text(ShareWords.WHO_GETS, style = MaterialTheme.typography.bodyMedium)
    Text(ShareWords.FORWARD, style = MaterialTheme.typography.bodyMedium)
    Text(if (s.tier == ShareTier.PRESIGNED) ShareWords.TIER_ONE else ShareWords.TIER_TWO, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(
        value = form.title,
        onValueChange = { v -> model.edit { it.copy(title = ShareSheetModel.fitTitle(v)) } },
        label = { Text(ShareWords.TITLE_FIELD) },
        supportingText = { Text(ShareWords.titleHint(form.title.length)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = { model.create() }, enabled = expiry != null, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareWords.CREATE)) }
}

/** One plain sentence and Close. */
@Composable
private fun Said(text: String, onClose: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareWords.CLOSE)) }
}

/**
 * A quiet button and the main one, side by side, each at least 48 dp tall; at a large font they share the row and wrap their words.
 * [mainFilled] false: another filled button is on the step already, so both are outlined.
 */
@Composable
private fun Buttons(quiet: Pair<String, () -> Unit>, main: Pair<String, () -> Unit>, mainFilled: Boolean = true) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.fillMaxWidth()) {
        val size = Modifier.weight(1f).heightIn(min = Spacing.touchTarget)
        OutlinedButton(onClick = quiet.second, modifier = size) { Text(dotCase(quiet.first)) }
        if (mainFilled) {
            Button(onClick = main.second, modifier = size) { Text(dotCase(main.first)) }
        } else {
            OutlinedButton(onClick = main.second, modifier = size) { Text(dotCase(main.first)) }
        }
    }
}

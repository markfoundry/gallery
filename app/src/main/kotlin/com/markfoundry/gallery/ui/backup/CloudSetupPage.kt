package com.markfoundry.gallery.ui.backup

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.cloud.CloudField
import com.markfoundry.gallery.backup.cloud.CloudForm
import com.markfoundry.gallery.backup.cloud.CloudFormCheck
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudSetupFlow
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.RestoreDidNotStop
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteFacts
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.backup.selected.SelectedBackups
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.drives.valueOr
import com.markfoundry.gallery.ui.drives.rememberOpenedStore
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.settings.SegmentedChoice
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.vault.SensitiveClip
import com.markfoundry.gallery.vault.android.VaultSecureWindow
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the setup is: the form, a request in flight, the new code to write down, or the code of a backup that is there. */
private sealed interface Step {
    data object Form : Step
    data object Working : Step
    class NewCode(val pending: CloudSetupFlow.Pending) : Step
    class Existing(val look: CloudSetupFlow.Look.ExistingRepository) : Step
}

/**
 * Back up photos > Back up to the cloud (sealed-bucket/spec/FORMAT.md section 6): the form, the consent sheet (before the first request),
 * Test connection, then either the new recovery code (shown once, its last 4 characters typed back) or the code of the backup
 * that is already in the folder. Nothing is saved until the repository is confirmed; leaving the page leaves nothing behind.
 * The key and the code live in memory here and are never put in saved state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudSetupPage(initial: CloudConfig, onClose: () -> Unit, onDone: (CloudConfig) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val flow = remember(context) {
        CloudSetupFlow(
            setupFor = { consent -> CloudSession.setup(context, consent) },
            forgetLocal = { CloudStores.forgetLocal(context) },
            forgetLedger = { id -> CloudStores.forgetLedger(context, id) },
            forgetSelections = { id -> SelectedBackups.forgetDestination(context, id) },
            // A restore from the bucket stops first: it holds the flag the backup's stop waits for (30 s for nothing otherwise). One that did not
            // stop ends the setup before anything is kept or stopped, with its own words (RestoreDidNotStop), so no key is saved under a run that is
            // still writing.
            stopRun = {
                if (!RestoreScheduler.stopAndWait(context)) throw RestoreDidNotStop()
                BackupScheduler.stopAndWait(context)
            },
            currentBucket = { CloudStores.currentBucket(context) },
            keepChoices = { done -> CloudStores.keepNewDestination(context, done) },
            forgetKey = { stillAsked -> CloudStores.forgetLeftKey(context, stillAsked) },
        )
    }
    var providerName by rememberSaveable { mutableStateOf(initial.provider.name) }
    var host by rememberSaveable { mutableStateOf(initial.host) }
    var region by rememberSaveable { mutableStateOf(initial.region) }
    var bucket by rememberSaveable { mutableStateOf(initial.bucket) }
    var prefix by rememberSaveable { mutableStateOf(initial.prefix.trimEnd('/')) }
    // The key never goes into saved state.
    var keyId by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf<Step>(Step.Form) }
    var problems by remember { mutableStateOf<Map<CloudField, String>>(emptyMap()) }
    var message by remember { mutableStateOf<Pair<String, String>?>(null) }
    var asking by remember { mutableStateOf<CloudFormCheck.Ok?>(null) }
    var busy by remember { mutableStateOf(false) }
    // The key this phone keeps is in the way and no destination is saved: this page's own "Stop using", its question, and while it runs.
    var canStopUsing by remember { mutableStateOf<CloudSetupFlow.LeftKey?>(null) }
    var askStopUsing by remember { mutableStateOf<CloudSetupFlow.LeftKey?>(null) }
    var stoppingUse by remember { mutableStateOf(false) }
    fun say(stop: CloudSetupFlow.Look.Stop) {
        message = stop.title to stop.body
        canStopUsing = stop.stopUsing
    }
    // The stop button of the Test connection that is running (Step.Working): Back closes its connection.
    var testing by remember { mutableStateOf<CloudSetupFlow.Cancel?>(null) }
    val provider = CloudProvider.of(providerName)
    // Each field can be brought into view and focused (the first one with a problem is, when Test connection finds some).
    val handles = remember { CloudField.entries.associateWith { FieldHandles() } }
    var reveal by remember { mutableStateOf<CloudField?>(null) }
    LaunchedEffect(reveal) {
        val field = reveal ?: return@LaunchedEffect
        // One frame first, so the field has its error line (and its full height) when it is scrolled to.
        withFrameNanos { }
        handles.getValue(field).reveal()
        reveal = null
    }
    fun form() = CloudForm(provider, host, region, bucket, keyId, secret, prefix)
    // A field that holds something wrong is called wrong when the user leaves it; one left empty is not, until Test connection asks.
    fun leave(field: CloudField) {
        problems = CloudFormRules.afterLeaving(problems, form(), field)
    }

    // A code that was made and not confirmed goes when the page does, and so does a setup that is still being made on another thread:
    // it writes nothing more to the bucket and keeps nothing on the phone (CloudSetupFlow.Attempt.cancel).
    DisposableEffect(Unit) {
        onDispose {
            testing?.cancel()
            (step as? Step.NewCode)?.pending?.discard()
            (step as? Step.Existing)?.look?.attempt?.cancel()
        }
    }
    fun back() {
        // Stop using cannot be left half way: what it did is said here, and a setup begun beside it would be forgotten with the old key.
        if (stoppingUse) return
        // Back ends the setup that is running: the connection is closed, nothing more is written and nothing is kept. The one exception is a setup
        // that already began to keep its secrets on the phone (a few milliseconds of local work): that finishes first, so it is never half kept.
        val attempt = (step as? Step.NewCode)?.pending?.attempt ?: (step as? Step.Existing)?.look?.attempt
        if (busy && attempt?.cancel() == false) return
        testing?.cancel()
        (step as? Step.NewCode)?.pending?.discard()
        attempt?.cancel()
        if (step is Step.Form || step is Step.Working) onClose() else step = Step.Form
    }
    BackHandler(onBack = ::back)

    fun finished(r: CloudSetupFlow.Finished): String? = when (r) {
        is CloudSetupFlow.Finished.Done -> null.also { onDone(r.config) }
        is CloudSetupFlow.Finished.Problem -> if (r.stopUsing == null) r.title + ". " + r.body else {
            // The way out is on the form: this setup is given up, and its words go there.
            (step as? Step.NewCode)?.pending?.discard()
            (step as? Step.Existing)?.look?.attempt?.cancel()
            step = Step.Form
            say(CloudSetupFlow.Look.Stop(r.title, r.body, r.stopUsing))
            null
        }
        CloudSetupFlow.Finished.WrongLastFour -> CloudText.LAST_FOUR_MISMATCH
        is CloudSetupFlow.Finished.WrongCode -> r.message
        CloudSetupFlow.Finished.Cancelled -> null
    }

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { PushedTopBar(CloudText.OPEN_TITLE, ::back, scroll) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = Spacing.centredSide(maxWidth)
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    .imePadding()
                    // The form scrolls across the whole width; a wide screen centres the fields with padding, not fields stretched across it.
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = side, vertical = Spacing.m),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                when (val s = step) {
                    Step.Form, Step.Working -> {
                        val working = s == Step.Working
                        Text(CloudText.FORM_INTRO, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SegmentedChoice(
                            labels = CloudText.providers.map(CloudText::providerLabel),
                            selected = provider.ordinal,
                            onSelect = { i ->
                                val next = CloudText.providers[i]
                                // The tab that is already chosen changes nothing: not the region, and not what the form said.
                                if (next == provider) return@SegmentedChoice
                                // An example is a hint, never text in the field: a tab leaves what was typed and clears a host that is only an example.
                                host = CloudFormRules.hostAfterSwitch(host, provider, next)
                                region = ""
                                providerName = next.name
                                // What was said about the old provider's endpoint or keys no longer applies.
                                problems = emptyMap()
                            },
                            description = "Provider",
                            enabled = !working,
                        )
                        val example = CloudFormRules.exampleHost(provider)
                        Field(
                            "Endpoint", host, { host = it; problems = problems - CloudField.HOST }, problems[CloudField.HOST], !working, handles.getValue(CloudField.HOST),
                            onLeave = { leave(CloudField.HOST) }, keyboard = KeyboardType.Uri, supporting = "For example $example", placeholder = example,
                        )
                        Field(
                            "Region", region, { region = it; problems = problems - CloudField.REGION }, problems[CloudField.REGION], !working, handles.getValue(CloudField.REGION),
                            onLeave = { leave(CloudField.REGION) }, supporting = CloudText.regionHint(provider, host),
                        )
                        Field(CloudText.BUCKET_FIELD, bucket, { bucket = it; problems = problems - CloudField.BUCKET }, problems[CloudField.BUCKET], !working, handles.getValue(CloudField.BUCKET), onLeave = { leave(CloudField.BUCKET) }, supporting = CloudText.BUCKET_FIELD_HELP)
                        // A password keyboard is the one that shows no suggestion strip and keeps nothing it learns: a key ID is not a word, and is the user's own.
                        Field(
                            CloudText.keyIdLabel(provider), keyId, { keyId = it; problems = problems - CloudField.KEY_ID }, problems[CloudField.KEY_ID], !working, handles.getValue(CloudField.KEY_ID),
                            onLeave = { leave(CloudField.KEY_ID) }, keyboard = KeyboardType.Password,
                        )
                        Field(
                            CloudText.secretLabel(provider), secret, { secret = it; problems = problems - CloudField.SECRET }, problems[CloudField.SECRET], !working, handles.getValue(CloudField.SECRET),
                            onLeave = { leave(CloudField.SECRET) },
                            keyboard = KeyboardType.Password,
                            transformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                            trailing = { TextButton(onClick = { revealed = revealed.not() }) { Text(if (revealed) CloudText.HIDE_SECRET else CloudText.SHOW_SECRET) } },
                        )
                        Field(
                            "Folder in your cloud (optional)", prefix, { prefix = it; problems = problems - CloudField.PREFIX }, problems[CloudField.PREFIX], !working, handles.getValue(CloudField.PREFIX),
                            onLeave = { leave(CloudField.PREFIX) }, supporting = "A name like phone. The backup goes in an empty folder only.",
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            for (part in CloudText.helpParts(provider)) {
                                Text(
                                    part.text,
                                    style = MaterialTheme.typography.bodySmall.let { if (part.mono) it.copy(fontFamily = FontFamily.Monospace) else it },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        message?.let { (title, body) ->
                            Text(
                                "$title. $body",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        canStopUsing?.let { key ->
                            OutlinedButton(onClick = { askStopUsing = key }, enabled = !working && !stoppingUse, modifier = Modifier.fillMaxWidth().testTag("cloud-setup-stop-using-btn")) {
                                Text(dotCase(CloudText.STOP_USING_KEY))
                            }
                        }
                        if (working || stoppingUse) {
                            Text(if (working) CloudText.TESTING else CloudText.STOP_USING_KEY_RUNNING, style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Button(
                            onClick = {
                                message = null
                                canStopUsing = null
                                when (val c = CloudFormCheck.check(form())) {
                                    is CloudFormCheck.Problems -> {
                                        // The first field with a problem, from the top, is scrolled to and focused, so the problem is not a screen away.
                                        problems = CloudFormRules.describe(form(), c)
                                        reveal = CloudFormRules.firstProblem(problems)
                                    }
                                    is CloudFormCheck.Ok -> {
                                        problems = emptyMap()
                                        asking = c
                                    }
                                }
                            },
                            enabled = !working && !stoppingUse,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(dotCase(CloudText.TEST)) }
                    }
                    is Step.NewCode -> NewCodeStep(
                        code = s.pending.code,
                        config = s.pending.attempt.config,
                        message = message?.first,
                        busy = busy,
                        onConfirm = { typed ->
                            message = null
                            busy = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { flow.finishNew(s.pending, typed) }
                                busy = false
                                finished(result)?.let { message = it to "" }
                            }
                        },
                    )
                    is Step.Existing -> ExistingStep(
                        message = message?.first,
                        busy = busy,
                        onContinue = { typed ->
                            message = null
                            busy = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { flow.finishExisting(s.look, typed) }
                                busy = false
                                finished(result)?.let { message = it to "" }
                            }
                        },
                    )
                }
            }
        }
    }

    askStopUsing?.let { key ->
        // The requests that still wait go with the key, as with the Back up page's Stop using: the question says so.
        val stopLeaves by produceState<String?>(null, key) {
            value = withContext(Dispatchers.IO) { CloudDeleteFacts.left(context).let { StopLeavesText.warning(it, known = it != null) } }
        }
        AlertDialog(
            onDismissRequest = { askStopUsing = null },
            title = { Text(CloudText.STOP_USING_KEY_TITLE) },
            text = {
                val body = if (key == CloudSetupFlow.LeftKey.UNREADABLE) CloudText.STOP_USING_KEY_BODY else CloudText.STOP_USING_KEY_BODY_ANOTHER
                Text(body + (stopLeaves?.let { "\n\n$it" } ?: ""))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        askStopUsing = null
                        stoppingUse = true
                        scope.launch {
                            val said = withContext(Dispatchers.IO) { flow.stopUsing(key) }
                            stoppingUse = false
                            say(said)
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("cloud-setup-stop-using-confirm-btn"),
                ) { Text(dotCase(CloudText.STOP_USING_KEY_CONFIRM)) }
            },
            dismissButton = { TextButton(onClick = { askStopUsing = null }, modifier = Modifier.testTag("cloud-setup-stop-using-cancel-btn")) { Text(dotCase(CloudText.CANCEL)) } },
        )
    }

    asking?.let { ok ->
        ModalBottomSheet(onDismissRequest = { asking = null }) {
            Column(Modifier.padding(horizontal = Spacing.screenMargin).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(CloudText.CONSENT_TITLE, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text(CloudText.consentBody(ok.config.host, ok.config.bucket), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.m)) {
                    OutlinedButton(onClick = { asking = null }, modifier = Modifier.weight(1f)) { Text(dotCase(CloudText.CANCEL)) }
                    Button(
                        onClick = {
                            asking = null
                            step = Step.Working
                            val stop = CloudSetupFlow.Cancel()
                            testing = stop
                            scope.launch {
                                val look = withContext(Dispatchers.IO) { flow.look(ok, consent = true, cancel = stop) }
                                testing = null
                                when (look) {
                                    is CloudSetupFlow.Look.Stop -> {
                                        say(look)
                                        step = Step.Form
                                    }
                                    is CloudSetupFlow.Look.NewRepository -> step = Step.NewCode(flow.newCode(look))
                                    is CloudSetupFlow.Look.ExistingRepository -> step = Step.Existing(look)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(dotCase(CloudText.CONSENT_ALLOW)) }
                }
            }
        }
    }
}

/** What a form field needs to be brought into view and focused from outside. */
@OptIn(ExperimentalFoundationApi::class)
private class FieldHandles {
    val focus = FocusRequester()
    val view = BringIntoViewRequester()

    /** Scrolls the field into view and puts the cursor in it. A field that is not on the screen (disabled, or gone) is left alone. */
    suspend fun reveal() {
        view.bringIntoView()
        try {
            focus.requestFocus()
        } catch (_: IllegalStateException) {
            // Not attached to a field now; the scroll above is all there is to do.
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    error: String?,
    enabled: Boolean,
    handles: FieldHandles,
    onLeave: () -> Unit,
    keyboard: KeyboardType = KeyboardType.Text,
    supporting: String? = null,
    placeholder: String? = null,
    transformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    // A field is checked when the user leaves it, not when it first shows as not focused.
    var hadFocus by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = placeholder?.let { hint -> { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = (error ?: supporting)?.let { text -> { Text(text, Modifier.semantics { if (error != null) liveRegion = LiveRegionMode.Polite }) } },
        visualTransformation = transformation,
        trailingIcon = trailing,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = keyboard, imeAction = ImeAction.Next),
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(handles.view)
            .focusRequester(handles.focus)
            .onFocusChanged { state ->
                if (hadFocus && !state.isFocused) onLeave()
                hadFocus = state.isFocused
            },
    )
}

/** The recovery code of a new backup: shown once, with the details a new phone needs, and the last 4 characters typed back before it is made. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun NewCodeStep(code: CloudCode, config: CloudConfig, message: String?, busy: Boolean, onConfirm: (String) -> Unit) {
    // The code is on this screen: no screenshot, no screen recording, a blank card in recent apps (the vault's own window flag).
    VaultSecureWindow()
    val context = LocalContext.current
    val activity = LocalActivity.current
    var typed by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    val matches = code.matchesLastFour(typed)
    Text(CloudText.CODE_TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    Text(CloudText.CODE_INTRO, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = containerShape(GalleryShape.l),
        modifier = Modifier
            .fillMaxWidth()
            .dotOutlined()
            // Read group by group, letters as letters ("K, 7, Q, M").
            .clearAndSetSemantics { contentDescription = "Recovery code. " + code.forSpeech().joinToString(". ") },
    ) {
        FlowRow(
            Modifier.padding(Spacing.cardPadding),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            val style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace, fontSize = CODE_SP.sp)
            for (group in code.groups) Text(group, style = style)
        }
    }
    OutlinedButton(
        onClick = {
            SensitiveClip.copy(context, activity, "Recovery code", code.text)
            copied = true
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(dotCase("Copy")) }
    Text(if (copied) CloudText.COPIED else CloudText.CLIPBOARD_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(CloudText.CODE_ALSO, style = MaterialTheme.typography.bodyMedium)
    Column {
        for ((name, value) in CloudText.detailLines(config)) {
            Text("$name: $value", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    // The sheet with the code and these details, saved or printed where the user chooses: the code is on this screen already, so nothing new is shown.
    RecoverySheetActions(code, config, guard = null)
    Text(CloudText.CONFIRM_LAST_FOUR, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Spacing.s))
    OutlinedTextField(
        value = typed,
        onValueChange = { typed = CloudCode.normalizeTyped(it).take(GROUP) },
        singleLine = true,
        isError = message != null,
        label = { Text("Last 4 characters") },
        supportingText = message?.let { m -> { Text(m, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = { onConfirm(typed) }, enabled = matches && !busy, modifier = Modifier.fillMaxWidth()) { Text(dotCase(CloudText.CREATE)) }
    if (rememberOpenedStore(CloudStores::config).valueOr(CloudConfig()).autoBackup) Text(CloudText.STARTS_BY_ITSELF, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The code of a backup that is in the folder already (a new phone, or a setup that was cut short). */
@Composable
private fun ExistingStep(message: String?, busy: Boolean, onContinue: (String) -> Unit) {
    // The code is typed here, in the open: the same protection.
    VaultSecureWindow()
    var typed by remember { mutableStateOf("") }
    Text(CloudText.EXISTING_TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
    Text(CloudText.EXISTING_INTRO, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(
        value = typed,
        onValueChange = { typed = CloudCode.formatPartial(it) },
        singleLine = true,
        isError = message != null,
        label = { Text(CloudText.CODE_FIELD) },
        supportingText = message?.let { m -> { Text(m, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = { onContinue(typed) }, enabled = typed.length >= MIN_TYPED && !busy, modifier = Modifier.fillMaxWidth()) { Text(dotCase(CloudText.CONTINUE)) }
    if (rememberOpenedStore(CloudStores::config).valueOr(CloudConfig()).autoBackup) Text(CloudText.STARTS_BY_ITSELF, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private const val CODE_SP = 20
private const val GROUP = 4
private const val MIN_TYPED = 8

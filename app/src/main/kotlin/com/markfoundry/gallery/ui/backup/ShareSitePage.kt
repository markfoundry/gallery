package com.markfoundry.gallery.ui.backup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.settings.RowContent
import com.markfoundry.gallery.ui.settings.RowSurface
import com.markfoundry.gallery.ui.settings.SettingSwitch
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.vault.android.VaultSecureWindow

/**
 * Share links > Share site ([ShareSiteModel]): the address and the optional owner token, Save, then the switch that allows the share service, Test
 * connection and Remove the owner token. The consent sheet names the exact host before anything is sent to it. The token is typed here, so the
 * window is secure (no screenshot, a blank Recents card), and it never goes into saved state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareSitePage(onClose: () -> Unit) {
    VaultSecureWindow()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model = remember(context) { ShareSiteModel(phoneSiteParts(context), scope) }
    LaunchedEffect(model) { model.load() }
    // Back ends a test that is waiting for an answer.
    DisposableEffect(model) { onDispose { model.stop() } }
    BackHandler(onBack = onClose)
    val state by model.state.collectAsStateWithLifecycle()
    var address by rememberSaveable { mutableStateOf("") }
    var filled by rememberSaveable { mutableStateOf(false) }
    var token by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(state.reading) {
        if (!state.reading && !filled) {
            address = state.facts?.host.orEmpty()
            filled = true
        }
    }
    val facts = state.facts
    val editable = !state.reading && !state.busy && state.destination

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { PushedTopBar(ShareLinksText.SITE_TITLE, onClose, scroll) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = Spacing.centredSide(maxWidth), vertical = Spacing.m),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(ShareLinksText.SITE_INTRO, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!state.destination) Text(if (state.unusable) ShareLinksText.UNUSABLE else ShareLinksText.NO_KEYS, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(ShareLinksText.ADDRESS) },
                    singleLine = true,
                    enabled = editable,
                    isError = state.addressProblem != null,
                    supportingText = { Problem(state.addressProblem, ShareLinksText.ADDRESS_HINT) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                // A password keyboard shows no suggestions and learns nothing: the token is a secret.
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(ShareLinksText.TOKEN) },
                    singleLine = true,
                    enabled = editable,
                    isError = state.tokenProblem != null,
                    supportingText = { Problem(state.tokenProblem, if (facts?.hasToken == true) ShareLinksText.TOKEN_KEPT else ShareLinksText.TOKEN_HINT) },
                    visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { TextButton(onClick = { revealed = !revealed }) { Text(if (revealed) ShareLinksText.HIDE else ShareLinksText.SHOW) } },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (model.save(address, token)) {
                            token = ""
                            revealed = false
                        }
                    },
                    enabled = editable,
                    modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase(ShareLinksText.SAVE)) }
                if (facts?.hasToken == true) {
                    RowSurface(
                        segmentShape(0, 1),
                        enabled = editable,
                        onClick = { model.setService(!facts.serviceReady) },
                        role = Role.Switch,
                        semantics = { toggleableState = ToggleableState(facts.serviceReady) },
                    ) {
                        RowContent(title = ShareLinksText.SERVICE_ROW, supporting = ShareLinksText.serviceRowSummary(facts.serviceReady), enabled = editable) {
                            SettingSwitch(facts.serviceReady, enabled = editable, onChange = null)
                        }
                    }
                    OutlinedButton(onClick = model::test, enabled = editable, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareLinksText.TEST)) }
                    TextButton(onClick = model::removeToken, enabled = editable, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareLinksText.REMOVE_TOKEN)) }
                }
                if (state.busy || state.reading) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.message?.let { m ->
                    Text(m, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        }
    }

    state.asking?.let { host ->
        ModalBottomSheet(onDismissRequest = model::notNow) {
            Column(Modifier.padding(horizontal = Spacing.screenMargin).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(ShareLinksText.consentTitle(host), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text(ShareLinksText.consentBody(host), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.m)) {
                    OutlinedButton(onClick = model::notNow, modifier = Modifier.weight(1f).heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareLinksText.NOT_NOW)) }
                    Button(onClick = model::allow, modifier = Modifier.weight(1f).heightIn(min = Spacing.touchTarget)) { Text(dotCase(ShareLinksText.ALLOW)) }
                }
            }
        }
    }
}

/** A field's problem, read out when it appears, or its hint. */
@Composable
private fun Problem(problem: String?, hint: String) {
    Text(problem ?: hint, Modifier.semantics { if (problem != null) liveRegion = LiveRegionMode.Polite })
}

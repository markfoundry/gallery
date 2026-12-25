package com.markfoundry.gallery.ui.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.vault.VaultController
import kotlinx.coroutines.launch

/**
 * The vault's key file is damaged ([com.markfoundry.gallery.vault.VaultState.Damaged]): says plainly that nothing can
 * open the items now, points to the export file as the way back, and offers "Start a new Vault" behind the strong
 * dialog (it deletes what is left). Close leaves everything as it is.
 */
@Composable
internal fun VaultDamaged(controller: VaultController, onClose: () -> Unit) {
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
        VaultTopRow(ToolbarAction("Close", Icons.Outlined.Close, onClose), motion = motion)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenMargin),
            verticalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            VaultHeadline(Icons.Outlined.ErrorOutline, VaultCopy.DAMAGED_TITLE, body = VaultCopy.DAMAGED_BODY)
            Surface(
                color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
                shape = containerShape(GalleryShape.l),
                modifier = Modifier.fillMaxWidth().dotOutlined().semantics(mergeDescendants = true) {},
            ) {
                Row(Modifier.padding(Spacing.cardPadding), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(Spacing.icon))
                    Text(VaultCopy.DAMAGED_EXPORT, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Column(Modifier.padding(Spacing.screenMargin), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            VaultButton(VaultCopy.DAMAGED_START_OVER, onClick = { confirm = true }, enabled = !working)
            TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(dotCase("Close")) }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            icon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null) },
            title = { Text(VaultCopy.DAMAGED_CONFIRM_TITLE) },
            text = { Text(VaultCopy.DAMAGED_CONFIRM_BODY) },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = false
                        working = true
                        // Setup takes over once the leftovers are gone (the state becomes NotSetUp).
                        scope.launch {
                            controller.discardDamaged()
                            working = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text(VaultCopy.DAMAGED_CONFIRM) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

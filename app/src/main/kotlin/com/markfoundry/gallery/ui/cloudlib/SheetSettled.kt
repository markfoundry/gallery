package com.markfoundry.gallery.ui.cloudlib

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/** Where a sheet is: [open] when it is at, and heading for, its full height. */
internal data class SheetAt(val open: Boolean, val offset: Float?)

/** Tells [set] whether the sheet of [positions] has stood open and still for [holdMs]: false again at every move. */
internal suspend fun sheetSettled(positions: Flow<SheetAt>, holdMs: Long = SETTLE_MS, set: (Boolean) -> Unit) = positions.collectLatest { at ->
    set(false)
    if (at.open) {
        delay(holdMs)
        set(true)
    }
}

/** A one-tap Confirm waits for this, so the second tap of a double tap never lands on it while the sheet slides up. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSettled(sheet: SheetState): State<Boolean> = produceState(false, sheet) {
    val positions = snapshotFlow {
        SheetAt(sheet.currentValue == SheetValue.Expanded && sheet.targetValue == SheetValue.Expanded, runCatching { sheet.requireOffset() }.getOrNull())
    }
    sheetSettled(positions) { value = it }
}

private const val SETTLE_MS = 250L

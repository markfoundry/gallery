package com.markfoundry.gallery.ui.viewer

/** What a tap on a details row does ([run]) and what TalkBack calls it ([label]). */
internal class RowTap(val label: String, val run: () -> Unit)

/**
 * A details row's own action when it has one, else copy (what a long press does), else nothing: a row that ripples
 * on a tap must do something. A row with neither (a "No location" line) gets no tap at all.
 */
internal fun rowTap(onClick: (() -> Unit)?, clickLabel: String, onCopy: (() -> Unit)?): RowTap? = when {
    onClick != null -> RowTap(clickLabel, onClick)
    onCopy != null -> RowTap(COPY_LABEL, onCopy)
    else -> null
}

internal const val COPY_LABEL = "Copy"

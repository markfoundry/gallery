package com.markfoundry.gallery.ui.viewer

/**
 * What a tap ([run], named [label] for TalkBack) and a long press ([long], named [longLabel]) on a details row do. No
 * long press when a tap already does the same thing: it would be announced as a second "Copy".
 */
internal class RowTap(val label: String, val run: () -> Unit, val longLabel: String?, val long: (() -> Unit)?)

/**
 * A details row's own action when it has one (a long press still copies), else copy, else nothing: a row that ripples
 * on a tap must do something. A row with neither (a "No location" line) gets no tap at all.
 */
internal fun rowTap(onClick: (() -> Unit)?, clickLabel: String, onCopy: (() -> Unit)?): RowTap? = when {
    onClick != null -> RowTap(clickLabel, onClick, if (onCopy != null) COPY_LABEL else null, onCopy)
    onCopy != null -> RowTap(COPY_LABEL, onCopy, null, null)
    else -> null
}

internal const val COPY_LABEL = "Copy"

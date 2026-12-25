package com.markfoundry.gallery.ui.people

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/**
 * The cue of an action that is still open ("Add name", "New person"). Standard shows it by colour (`primary`, the
 * accent). Under Dot `primary` is `onSurface`, so colour says nothing: the label gets a dotted capsule instead, the
 * Dot mark of "this could be" (DESIGN-DOT 3.3). Put it after the target's own size modifiers, so the capsule hugs the
 * label and the 48 dp touch target stays outside it. Nothing in Standard.
 */
@Composable
internal fun Modifier.dotCue(): Modifier =
    if (LocalUiStyle.current.isDot) {
        dottedBorder(MaterialTheme.colorScheme.outline, CircleShape).padding(horizontal = Spacing.s, vertical = Spacing.xs)
    } else {
        this
    }

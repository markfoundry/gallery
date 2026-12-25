package com.markfoundry.gallery.ui.viewer.cutout

/** What the cut-out is shown on while previewing. The saved and shared PNG is always see-through. */
internal enum class CutoutBackground(val label: String) {
    TRANSPARENT("See-through"),
    WHITE("White"),
    BLACK("Black"),
    ACCENT("Colour"),
}

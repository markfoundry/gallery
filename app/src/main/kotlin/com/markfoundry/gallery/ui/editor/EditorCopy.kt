package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.actions.UndoPlan
import com.markfoundry.gallery.edit.AdjustParam
import com.markfoundry.gallery.edit.FilterSpec
import com.markfoundry.gallery.edit.InkTool
import com.markfoundry.gallery.edit.ReplaceBlock

/** The editor's tools, in tab order (5.11). */
enum class EditorTool(val label: String, val resetLabel: String) {
    CROP("Crop", "Reset crop"),
    ADJUST("Adjust", "Reset adjustments"),
    FILTERS("Filters", "Reset filters"),
    MARKUP("Markup", "Clear markup"),
}

/** The Markup tool's modes (5.15): two inks, text and the eraser. */
enum class MarkupMode(val label: String) {
    PEN("Pen"),
    HIGHLIGHTER("Highlighter"),
    TEXT("Text"),
    ERASER("Eraser"),
    ;

    val ink: InkTool? get() = when (this) {
        PEN -> InkTool.PEN
        HIGHLIGHTER -> InkTool.HIGHLIGHTER
        else -> null
    }
}

/** A markup colour and its name for TalkBack. */
data class InkColour(val name: String, val argb: Int)

/** Final English copy for the editor (5.11 to 5.15), in one place. Sentence case, no exclamation marks. */
object EditorCopy {
    const val CANCEL = "Cancel"
    const val SAVE = "Save"
    const val SAVING = "Saving..."
    const val UNDO = "Undo"
    const val REDO = "Redo"
    const val MORE = "More options"
    const val SHOW_ORIGINAL = "Show original"
    const val ORIGINAL = "Original"
    const val EDITED_PHOTO = "Photo being edited"
    const val DISCARD_TITLE = "Discard changes?"
    const val DISCARD_BODY = "Your edits to this photo will be lost. The original stays as it is."
    const val KEEP_EDITING = "Keep editing"
    const val DISCARD = "Discard"
    const val SAVE_FAILED = "Could not save. Free up some space and try again."
    const val SAVED = "Saved as a copy"
    const val VIEW = "View"
    const val OPEN_FAILED = "This photo could not be opened"
    const val OPEN_FAILED_BODY = "Nothing was changed."
    const val TOO_LARGE = "This photo is too large to edit on this phone"
    const val TOO_LARGE_BODY = "It has more pixels than this phone can hold in memory at once. Nothing was changed."
    const val SAVE_TOO_LARGE = "Could not save. This photo is too large to edit on this phone."
    const val CLOSE = "Close"
    const val TOOLS = "Editing tools"

    // Save choice (owner request 12-25)
    const val SAVE_TITLE = "Save edit"
    const val SAVE_AS_COPY = "Save as copy"
    const val SAVE_AS_COPY_LINE = "A new photo next to the original. The original stays as it is."
    const val REPLACE = "Replace original"
    const val REPLACE_LINE = "The edit is written over this photo, same name and folder. Undo works for an hour."
    const val ALWAYS = "Always do this"
    const val ALWAYS_LINE = "Change it later in Settings, Viewer, When saving an edit."
    const val REPLACED = "Replaced original"
    const val ORIGINAL_BACK = "Original put back"
    const val ORIGINAL_BACK_ALL = "Original put back, with the changes made after your edit taken back too"
    const val RESTORE_ORIGINAL = "Restore original"

    /** The photo changed after the backup was made: the original is not put over it, it is saved next to it, with the location it has. */
    const val RESTORE_ORIGINAL_AS_COPY = "Save original as a copy, with its location"

    /** The same, for an original that holds no location. */
    const val RESTORE_ORIGINAL_AS_COPY_PLAIN = "Save original as a copy"

    /** What the menu says for what Undo would do ([UndoPlan]): only what is true. */
    fun restoreLabel(plan: UndoPlan): String = when (plan) {
        UndoPlan.SAVES_COPY_WITH_LOCATION -> RESTORE_ORIGINAL_AS_COPY
        UndoPlan.SAVES_COPY -> RESTORE_ORIGINAL_AS_COPY_PLAIN
        UndoPlan.PUTS_BACK, UndoPlan.UNKNOWN -> RESTORE_ORIGINAL
    }
    const val REPLACE_DECLINED = "Nothing changed. Android was not allowed to change this photo."
    const val UNDO_GONE = "The original is no longer kept. Nothing changed."
    /** A replace or restore that ended in an unexpected error: what is true now is not known here. */
    const val CHANGE_UNFINISHED = "Could not finish changing this photo. Open it again to check it."

    /** What a failed replace or restore did, in one line (5.46: what happened, then what is true now). */
    fun replaceFailed(problem: ReplaceProblem): String = when (problem) {
        ReplaceProblem.RESTORED -> "Could not replace the original. It is as it was."
        ReplaceProblem.STALE -> "This photo was not as it was when the change was prepared: an earlier, unfinished change of it was put right first. Nothing was written. Try again."
        ReplaceProblem.SAVED_AS_COPY -> "Could not replace the original. Its old version was saved as a copy next to it."
        ReplaceProblem.KEPT_IN_APP -> "Could not replace the original. Its old version is kept in ${AppInfo.NAME}. The next time the app opens it is put back, or saved as a copy next to the photo if that is not possible."
        ReplaceProblem.NO_SPACE -> "Not enough free space for a backup of the original. Nothing changed."
        ReplaceProblem.CHANGED_SINCE -> "This photo was changed since your last edit of it, so the old version was not put over it, and a copy of it could not be saved either. Nothing changed. Free some storage space, then try Undo again within the hour."
        ReplaceProblem.ORIGINAL_SAVED_AS_COPY -> "This photo was changed since your last edit of it, so the old version was saved as a copy next to it instead. The copy is the original as it was. The photo is as it is."
        ReplaceProblem.UNSETTLED -> "An earlier change of this photo is not finished and could not be put right yet. Nothing changed. Check that the photo can be read (card in, location access on) and that there is free space, then open the app again and try once more."
        ReplaceProblem.LOCATION_HIDDEN -> ReplaceBlock.LOCATION_HIDDEN.text
        ReplaceProblem.COULD_NOT_ASK -> "Android could not ask to change this photo, or the question went unanswered. Nothing changed. Try again."
        ReplaceProblem.GONE -> "The original could not be read. Nothing changed."
        ReplaceProblem.BAD_OUTPUT, ReplaceProblem.BACKUP -> "Could not replace the original. Nothing changed."
    }

    // Crop (5.12)
    const val ROTATE_LEFT = "Rotate left"
    const val FLIP = "Flip horizontally"
    const val RESET = "Reset"
    const val STRAIGHTEN = "Straighten"
    const val CROP_FRAME = "Crop frame"
    const val CROP_TIGHTER = "Crop tighter"
    const val CROP_WIDER = "Crop wider"
    const val MOVE_LEFT = "Move left"
    const val MOVE_RIGHT = "Move right"
    const val MOVE_UP = "Move up"
    const val MOVE_DOWN = "Move down"
    const val ASPECT = "Aspect ratio"

    // Adjust (5.13)
    const val AUTO = "Auto"

    // Filters (5.14)
    const val INTENSITY = "Intensity"

    // Markup (5.15)
    const val DONE = "Done"
    const val TYPE_SOMETHING = "Type something"
    const val BACKGROUND = "Background"
    const val THIN = "thin"
    const val THICK = "thick"
    const val WIDTH = "Width"
    const val ADD_TEXT = "Add text"
    const val TEXT_LABEL = "Text label"
    const val COLOURS = "Colours"

    /** Light and colour controls in the chip row's order (5.13). Vibrance stays in the engine but has no chip. */
    val adjustChips: List<AdjustParam> = listOf(
        AdjustParam.EXPOSURE, AdjustParam.CONTRAST, AdjustParam.HIGHLIGHTS, AdjustParam.SHADOWS, AdjustParam.SATURATION,
        AdjustParam.WARMTH, AdjustParam.TINT, AdjustParam.SHARPEN, AdjustParam.VIGNETTE,
    )

    /** Seven colours (5.15): white, black, red, yellow, green, blue, persimmon. Ink colours are content, not theme. */
    val inkColours: List<InkColour> = listOf(
        InkColour("White", 0xFFFFFFFF.toInt()),
        InkColour("Black", 0xFF000000.toInt()),
        InkColour("Red", 0xFFE5484D.toInt()),
        InkColour("Yellow", 0xFFF5D90A.toInt()),
        InkColour("Green", 0xFF30A46C.toInt()),
        InkColour("Blue", 0xFF3E63DD.toInt()),
        InkColour("Persimmon", 0xFFCC4A1E.toInt()),
    )

    /** "Brightness +24" (the number is drawn in primary by the caller). */
    fun adjustValue(p: AdjustParam, v: Int): String = "${p.label} ${RulerMath.signed(v.toFloat())}"

    /** TalkBack reads the control's name, then this: "Brightness, plus 24". */
    fun adjustState(v: Int): String = RulerMath.spoken(v.toFloat())

    /** "-3.5 deg", "0 deg". */
    fun degrees(v: Float): String = "${RulerMath.signed(v)} deg"

    /** TalkBack reads "Straighten, minus 3.5 degrees". */
    fun degreesState(v: Float): String = "${RulerMath.spoken(v)} degrees"

    /** "Warm 70". */
    fun filterValue(spec: FilterSpec, intensity: Int): String = "${spec.name} $intensity"

    /** "Warm, filter, selected". */
    fun filterSpoken(spec: FilterSpec, selected: Boolean): String = if (selected) "${spec.name}, filter, selected" else "${spec.name}, filter"

    /** "Intensity, 70 percent". */
    fun intensitySpoken(v: Int): String = "$INTENSITY, $v percent"

    /** "Width, 12". */
    fun widthSpoken(v: Int): String = "$WIDTH, $v"

    /** TalkBack's position for a tool tab: "2 of 4". */
    fun tabPosition(tool: EditorTool): String = "${tool.ordinal + 1} of ${EditorTool.entries.size}"
}

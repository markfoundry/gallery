package com.markfoundry.gallery.edit

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A rectangle in 0..1 units of the upright image (after EXIF orientation, quarter turns and flip). */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isFull: Boolean get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f

    /** Inside 0..1 and at least [MIN] on each side. */
    fun clamped(): NormRect {
        val l = left.coerceIn(0f, 1f - MIN)
        val t = top.coerceIn(0f, 1f - MIN)
        return NormRect(l, t, right.coerceIn(l + MIN, 1f), bottom.coerceIn(t + MIN, 1f))
    }

    /** The same area after the image turns 90 degrees clockwise. */
    fun turnedClockwise() = NormRect(1f - bottom, left, 1f - top, right)

    /** The same area after the image is mirrored left to right. */
    fun mirrored() = NormRect(1f - right, top, 1f - left, bottom)

    companion object {
        val FULL = NormRect(0f, 0f, 1f, 1f)
        const val MIN = 0.01f
    }
}

/** Crop aspect chips (5.12). [ratio] is width / height; null means free or the photo's own. */
enum class Aspect(val label: String, val ratio: Float?) {
    FREE("Free", null),
    ORIGINAL("Original", null),
    SQUARE("1:1", 1f),
    R4_3("4:3", 4f / 3f),
    R3_4("3:4", 3f / 4f),
    R16_9("16:9", 16f / 9f),
    R9_16("9:16", 9f / 16f),
    ;

    /** The chip that keeps the same shape after a quarter turn. */
    fun turned(): Aspect = when (this) {
        R4_3 -> R3_4
        R3_4 -> R4_3
        R16_9 -> R9_16
        R9_16 -> R16_9
        else -> this
    }
}

/**
 * Where the output comes from. Order of operations: EXIF orientation, then [flipH], then [quarterTurns]
 * clockwise (that gives the "upright" frame [crop] is measured in), then [straighten] about the crop
 * centre, scaled just enough that the crop never shows empty corners.
 */
data class Geometry(
    val crop: NormRect = NormRect.FULL,
    val aspect: Aspect = Aspect.FREE,
    /** Degrees, -45..45, positive turns the picture clockwise. */
    val straighten: Float = 0f,
    val quarterTurns: Int = 0,
    val flipH: Boolean = false,
) {
    val isIdentity: Boolean get() = crop.isFull && straighten == 0f && quarterTurns == 0 && !flipH

    fun turnedClockwise() = copy(
        crop = crop.turnedClockwise(),
        aspect = aspect.turned(),
        quarterTurns = (quarterTurns + 1) % 4,
    )

    /**
     * Mirror in the current view. Mirroring after an odd number of turns is a vertical flip of the stored
     * frame, which is the same as flipH plus a half turn: (flip, q) becomes (!flip, -q).
     */
    fun mirrored() = copy(
        crop = crop.mirrored(),
        straighten = -straighten,
        quarterTurns = (4 - quarterTurns) % 4,
        flipH = !flipH,
    )

    companion object {
        const val MAX_STRAIGHTEN = 45f
    }
}

/** Light and colour controls (5.13). Exposure is labelled "Brightness" in the UI. */
enum class AdjustParam(val key: String, val label: String, val min: Int, val max: Int) {
    EXPOSURE("exposure", "Brightness", -100, 100),
    CONTRAST("contrast", "Contrast", -100, 100),
    HIGHLIGHTS("highlights", "Highlights", -100, 100),
    SHADOWS("shadows", "Shadows", -100, 100),
    SATURATION("saturation", "Saturation", -100, 100),
    VIBRANCE("vibrance", "Vibrance", -100, 100),
    WARMTH("warmth", "Warmth", -100, 100),
    TINT("tint", "Tint", -100, 100),
    SHARPEN("sharpen", "Sharpen", 0, 100),
    VIGNETTE("vignette", "Vignette", 0, 100),
    ;

    companion object {
        fun ofKey(key: String): AdjustParam? = entries.firstOrNull { it.key == key }

        /** What "Auto" sets (5.13). */
        val AUTO = listOf(EXPOSURE, CONTRAST, HIGHLIGHTS, SHADOWS)
    }
}

/** One value per [AdjustParam], all 0 by default. */
class Adjustments private constructor(private val values: List<Int>) {
    constructor() : this(List(AdjustParam.entries.size) { 0 })

    operator fun get(p: AdjustParam): Int = values[p.ordinal]

    fun with(p: AdjustParam, value: Int): Adjustments =
        Adjustments(values.toMutableList().also { it[p.ordinal] = value.coerceIn(p.min, p.max) })

    val isZero: Boolean get() = values.all { it == 0 }

    override fun equals(other: Any?) = other is Adjustments && other.values == values
    override fun hashCode() = values.hashCode()
    override fun toString() = AdjustParam.entries.filter { this[it] != 0 }.joinToString(prefix = "Adjustments(", postfix = ")") { "${it.key}=${this[it]}" }
}

/** The chosen filter (5.14). Intensity 0..100, default 70. */
data class FilterChoice(val id: String = Filters.NONE, val intensity: Int = DEFAULT_INTENSITY) {
    val isNone: Boolean get() = id == Filters.NONE || intensity == 0

    companion object {
        const val DEFAULT_INTENSITY = 70
    }
}

/** Everything an edit does, folded from the stack. The default value is "no edit". */
data class EditState(
    val geometry: Geometry = Geometry(),
    val adjust: Adjustments = Adjustments(),
    val autoOn: Boolean = false,
    val filter: FilterChoice = FilterChoice(),
    /** Markup on top of the photo, in drawing order (5.15). */
    val marks: List<Mark> = emptyList(),
) {
    val isEdited: Boolean get() = this != EditState()

    /** Light, colour or filter changes (Adjust and Filters). */
    val hasColorEdits: Boolean get() = !adjust.isZero || !filter.isNone

    /** Anything beyond crop, rotate and flip: colour edits or markup. */
    val hasPixelEdits: Boolean get() = hasColorEdits || marks.isNotEmpty()

    fun apply(op: EditOp): EditState = when (op) {
        is EditOp.Crop -> copy(geometry = geometry.copy(crop = op.rect.clamped(), aspect = op.aspect))
        is EditOp.Straighten -> copy(geometry = geometry.copy(straighten = op.degrees.coerceIn(-Geometry.MAX_STRAIGHTEN, Geometry.MAX_STRAIGHTEN)))
        is EditOp.Rotate -> {
            var g = geometry
            repeat(((op.clockwiseTurns % 4) + 4) % 4) { g = g.turnedClockwise() }
            copy(geometry = g)
        }
        EditOp.Flip -> copy(geometry = geometry.mirrored())
        is EditOp.Adjust -> copy(adjust = adjust.with(op.param, op.value))
        is EditOp.Auto -> {
            var a = adjust
            for (p in AdjustParam.AUTO) a = a.with(p, if (op.on) op.values[p] else 0)
            copy(adjust = a, autoOn = op.on)
        }
        is EditOp.Filter -> copy(filter = FilterChoice(op.id, op.intensity.coerceIn(0, 100)))
        is EditOp.Draw -> copy(marks = put(op.stroke))
        is EditOp.PutText -> copy(marks = put(op.text))
        is EditOp.Erase -> copy(marks = marks.filter { it.id !in op.ids })
        is EditOp.Reset -> when (op.scope) {
            ResetScope.ALL -> EditState()
            ResetScope.GEOMETRY -> copy(geometry = Geometry())
            ResetScope.ADJUST -> copy(adjust = Adjustments(), autoOn = false)
            ResetScope.FILTER -> copy(filter = FilterChoice())
            ResetScope.MARKUP -> copy(marks = emptyList())
        }
    }

    /** [m] replaces the mark with its id (keeping its place in the drawing order) or goes on top. */
    private fun put(m: Mark): List<Mark> {
        val at = marks.indexOfFirst { it.id == m.id }
        return if (at < 0) marks + m else marks.toMutableList().also { it[at] = m }
    }
}

enum class ResetScope { ALL, GEOMETRY, ADJUST, FILTER, MARKUP }

/** One user action. The stack stores these, never pixels. */
sealed interface EditOp {
    data class Crop(val rect: NormRect, val aspect: Aspect = Aspect.FREE) : EditOp
    data class Straighten(val degrees: Float) : EditOp
    data class Rotate(val clockwiseTurns: Int) : EditOp
    data object Flip : EditOp
    data class Adjust(val param: AdjustParam, val value: Int) : EditOp

    /** Auto on with the values it chose from the histogram (stored, so the export never recomputes them). */
    data class Auto(val on: Boolean, val values: Adjustments = Adjustments()) : EditOp
    data class Filter(val id: String, val intensity: Int = FilterChoice.DEFAULT_INTENSITY) : EditOp

    /** A finished pen or highlighter line (one op per lift of the finger). */
    data class Draw(val stroke: Stroke) : EditOp

    /** Adds a text label, or replaces the one with the same id (edit, move, resize). */
    data class PutText(val text: TextMark) : EditOp

    /** Removes whole marks (the eraser: everything one touch crossed). */
    data class Erase(val ids: List<Int>) : EditOp
    data class Reset(val scope: ResetScope) : EditOp
}

/**
 * The non-destructive edit history: a list of ops and a cursor. [state] folds ops[0 until cursor].
 * Immutable, so Compose can hold it in a plain state and process death can keep it via [toJson].
 * Sliders show a pending op with [preview] while dragging and [push] once on release, so undo steps
 * through gestures, not frames.
 */
class EditStack private constructor(val ops: List<EditOp>, val cursor: Int) {
    constructor() : this(emptyList(), 0)

    val state: EditState by lazy { ops.subList(0, cursor).fold(EditState()) { s, op -> s.apply(op) } }

    val canUndo: Boolean get() = cursor > 0
    val canRedo: Boolean get() = cursor < ops.size

    /** Adds [op] after the cursor (dropping the redo tail). An op that changes nothing is ignored. */
    fun push(op: EditOp): EditStack {
        if (state.apply(op) == state) return this
        return EditStack(ops.subList(0, cursor) + op, cursor + 1)
    }

    fun undo(): EditStack = if (canUndo) EditStack(ops, cursor - 1) else this
    fun redo(): EditStack = if (canRedo) EditStack(ops, cursor + 1) else this

    /** Back to the original, as one undoable step. */
    fun revert(): EditStack = push(EditOp.Reset(ResetScope.ALL))

    /** The state with [pending] applied on top, without recording it. */
    fun preview(pending: EditOp?): EditState = if (pending == null) state else state.apply(pending)

    /** A mark id no op of this stack has used. */
    fun nextMarkId(): Int = Markup.nextId(ops)

    fun toJson(): String = JSONObject()
        .put("v", VERSION)
        .put("cursor", cursor)
        .put("ops", JSONArray().apply { ops.forEach { put(EditJson.encode(it)) } })
        .toString()

    override fun equals(other: Any?) = other is EditStack && other.ops == ops && other.cursor == cursor
    override fun hashCode() = ops.hashCode() * 31 + cursor

    companion object {
        /** Bump when the JSON changes shape; [fromJson] refuses versions it does not know. */
        const val VERSION = 1

        /** Null for anything that is not a valid version-1 stack (the editor then starts fresh). */
        fun fromJson(text: String?): EditStack? {
            if (text.isNullOrBlank()) return null
            return try {
                val o = JSONObject(text)
                if (o.optInt("v", -1) != VERSION) return null
                val arr = o.getJSONArray("ops")
                val ops = List(arr.length()) { EditJson.decode(arr.getJSONObject(it)) ?: return null }
                val cursor = o.getInt("cursor")
                if (cursor !in 0..ops.size) return null
                EditStack(ops, cursor)
            } catch (_: JSONException) {
                null
            }
        }
    }
}

internal object EditJson {
    fun encode(op: EditOp): JSONObject = JSONObject().apply {
        when (op) {
            is EditOp.Crop -> put("op", "crop").put("l", op.rect.left.toDouble()).put("t", op.rect.top.toDouble())
                .put("r", op.rect.right.toDouble()).put("b", op.rect.bottom.toDouble()).put("aspect", op.aspect.name)
            is EditOp.Straighten -> put("op", "straighten").put("deg", op.degrees.toDouble())
            is EditOp.Rotate -> put("op", "rotate").put("turns", op.clockwiseTurns)
            EditOp.Flip -> put("op", "flip")
            is EditOp.Adjust -> put("op", "adjust").put("param", op.param.key).put("value", op.value)
            is EditOp.Auto -> put("op", "auto").put("on", op.on)
                .put("values", JSONObject().apply { AdjustParam.AUTO.forEach { put(it.key, op.values[it]) } })
            is EditOp.Filter -> put("op", "filter").put("id", op.id).put("intensity", op.intensity)
            is EditOp.Draw -> op.stroke.let { s ->
                put("op", "draw").put("id", s.id).put("tool", s.tool.name).put("color", s.color).put("w", s.width.toDouble())
                    .put("pts", PointCodec.encode(s.points))
                s.pressure?.let { put("prs", PointCodec.encodePressure(it)) }
            }
            is EditOp.PutText -> op.text.let { t ->
                put("op", "text").put("id", t.id).put("text", t.text).put("x", t.x.toDouble()).put("y", t.y.toDouble())
                    .put("size", t.size.toDouble()).put("color", t.color).put("filled", t.filled).put("angle", t.angle.toDouble())
            }
            is EditOp.Erase -> put("op", "erase").put("ids", JSONArray().apply { op.ids.forEach { put(it) } })
            is EditOp.Reset -> put("op", "reset").put("scope", op.scope.name)
        }
    }

    fun decode(o: JSONObject): EditOp? = when (o.optString("op")) {
        "crop" -> EditOp.Crop(
            NormRect(o.getDouble("l").toFloat(), o.getDouble("t").toFloat(), o.getDouble("r").toFloat(), o.getDouble("b").toFloat()),
            Aspect.entries.firstOrNull { it.name == o.optString("aspect") } ?: Aspect.FREE,
        )
        "straighten" -> EditOp.Straighten(o.getDouble("deg").toFloat())
        "rotate" -> EditOp.Rotate(o.getInt("turns"))
        "flip" -> EditOp.Flip
        "adjust" -> AdjustParam.ofKey(o.optString("param"))?.let { EditOp.Adjust(it, o.getInt("value")) }
        "auto" -> {
            val v = o.optJSONObject("values")
            var a = Adjustments()
            for (p in AdjustParam.AUTO) a = a.with(p, v?.optInt(p.key, 0) ?: 0)
            EditOp.Auto(o.getBoolean("on"), a)
        }
        "filter" -> EditOp.Filter(o.getString("id"), o.getInt("intensity"))
        "draw" -> {
            val tool = InkTool.entries.firstOrNull { it.name == o.optString("tool") }
            val pts = PointCodec.decode(o.optString("pts"))
            val prs = if (o.has("prs")) PointCodec.decodePressure(o.getString("prs")) else null
            if (tool == null || pts == null) null else EditOp.Draw(Stroke(o.getInt("id"), tool, o.getInt("color"), o.getDouble("w").toFloat(), pts, prs))
        }
        "text" -> EditOp.PutText(
            TextMark(
                o.getInt("id"), o.getString("text"), o.getDouble("x").toFloat(), o.getDouble("y").toFloat(),
                o.getDouble("size").toFloat(), o.getInt("color"), o.getBoolean("filled"), o.getDouble("angle").toFloat(),
            ),
        )
        "erase" -> o.getJSONArray("ids").let { a -> EditOp.Erase(List(a.length()) { a.getInt(it) }) }
        "reset" -> ResetScope.entries.firstOrNull { it.name == o.optString("scope") }?.let { EditOp.Reset(it) }
        else -> null
    }
}

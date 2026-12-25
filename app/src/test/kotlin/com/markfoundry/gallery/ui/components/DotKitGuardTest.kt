package com.markfoundry.gallery.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Dot style reaches Material's sheets, dialogs, menus, pickers, controls, chips, indicators and snackbars only
 * through the drop-in wrappers in `ui/components/dot/` (same names and parameters, Dot only when the style is on). A
 * screen that imports one of these straight from `androidx.compose.material3` (or uses the wildcard, or the fully
 * qualified name) would draw plain Material while the app is in Dot, the bug the owner found on the phone. This scans
 * every main source file outside the kit and fails on such a use, unless [allowed] names the file and the component
 * with a reason. An allow-list entry that no longer matches anything fails too, so the list cannot go stale.
 */
class DotKitGuardTest {
    private val main = File("src/main/kotlin/com/markfoundry/gallery")
    private val kit = "ui/components/dot/"

    /** Material components that must come from the Dot kit. The ones without a wrapper yet need one before any use. */
    private val guarded = setOf(
        "AlertDialog", "BasicAlertDialog", "ModalBottomSheet", "DropdownMenu", "SnackbarHost",
        "DatePicker", "DatePickerDialog", "DateRangePicker", "TimePicker", "TimePickerDialog", "TimeInput",
        "Slider", "RangeSlider", "VerticalSlider", "Switch", "Checkbox", "TriStateCheckbox", "RadioButton",
        "FilterChip", "AssistChip", "InputChip", "SuggestionChip", "ElevatedFilterChip", "ElevatedAssistChip", "ElevatedSuggestionChip",
        "LinearProgressIndicator", "CircularProgressIndicator", "LinearWavyProgressIndicator", "CircularWavyProgressIndicator",
        "FilledTonalButton", "FilledTonalIconButton",
    )

    /** Justified exceptions: file (relative to the package root) to component to the reason. */
    private val allowed: Map<String, Map<String, String>> = mapOf(
        "ui/editor/EditorScreen.kt" to listOf(
            "AlertDialog", "DropdownMenu", "LinearProgressIndicator", "CircularProgressIndicator", "CircularWavyProgressIndicator", "SnackbarHost",
        ).associateWith { SAVE_FLOW },
        "ui/dates/DateEditDialog.kt" to listOf("AlertDialog", "FilterChip", "LinearProgressIndicator").associateWith { DATE_FLOW },
        "ui/AppRoot.kt" to mapOf("SnackbarHost" to "The shell is the integrator's file; it swaps this import when it applies the Dot kit diff."),
    )

    private fun importRule(name: String) = Regex("""^import\s+androidx\.compose\.material3\.$name(\s+as\s+\w+)?\s*$""")
    private val wildcard = Regex("""^import\s+androidx\.compose\.material3\.\*\s*$""")
    private fun qualifiedRule(name: String) = Regex("""(?<![\w.])androidx\.compose\.material3\.$name\s*\(""")

    /** The guarded components [source] takes straight from Material ("*" for a wildcard import). Comments are ignored. */
    internal fun violations(source: String): Set<String> {
        val found = mutableSetOf<String>()
        for (raw in source.lines()) {
            val line = raw.substringBefore("//").trim()
            if (line.startsWith("*") || line.startsWith("/*")) continue
            if (wildcard.matches(line)) found += "*"
            for (n in guarded) {
                if (importRule(n).matches(line) || qualifiedRule(n).containsMatchIn(line)) found += n
            }
        }
        return found
    }

    @Test
    fun screensUseTheDotKitWrappers() {
        assertTrue("run from the app module: ${main.absolutePath}", main.isDirectory)
        val used = main.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(main).invariantSeparatorsPath to it }
            .filterNot { (rel, _) -> rel.startsWith(kit) }
            .associate { (rel, f) -> rel to violations(f.readText()) }
            .filterValues { it.isNotEmpty() }
        val bad = used.flatMap { (file, names) -> names.filter { allowed[file]?.containsKey(it) != true }.map { "$file: $it" } }
        assertTrue(
            "Import these from com.markfoundry.gallery.ui.components.dot (the Dot kit), not androidx.compose.material3, " +
                "or add a Dot wrapper first, or allow-list them here with a reason:\n" + bad.sorted().joinToString("\n"),
            bad.isEmpty(),
        )
        val stale = allowed.flatMap { (file, names) -> names.keys.filter { used[file]?.contains(it) != true }.map { "$file: $it" } }
        assertTrue("Allow-list entries that match nothing any more (remove them):\n" + stale.sorted().joinToString("\n"), stale.isEmpty())
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val source = """
            import androidx.compose.material3.AlertDialog
            import androidx.compose.material3.Slider as MSlider
            import androidx.compose.material3.SliderDefaults
            import androidx.compose.material3.DropdownMenuItem
            import com.markfoundry.gallery.ui.components.dot.Switch
            // import androidx.compose.material3.Checkbox
            val x = androidx.compose.material3.RadioButton(selected = true, onClick = null)
            RulerSlider(value) ; SettingSwitch(true)
        """.trimIndent()
        assertEquals(setOf("AlertDialog", "Slider", "RadioButton"), violations(source))
        assertEquals(setOf("*"), violations("import androidx.compose.material3.*"))
        assertEquals(emptySet<String>(), violations("import androidx.compose.material3.SnackbarHostState\nimport androidx.compose.material3.DatePickerDefaults"))
    }

    private companion object {
        const val SAVE_FLOW = "The editor's top bar and Save flow belong to the save-options work this round; swap these imports when it merges."
        const val DATE_FLOW = "The date dialog's choose step and option rows belong to the save-options work this round; only its pickers are Dot here."
    }
}

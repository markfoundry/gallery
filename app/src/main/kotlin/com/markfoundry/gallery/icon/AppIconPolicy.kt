package com.markfoundry.gallery.icon

import com.markfoundry.gallery.settings.AppIconChoice

/**
 * The two launcher entries (`<activity-alias>` in the manifest) of which exactly one is enabled. [alias] is the full component class
 * name, the one the merged manifest and the reviewed list carry; [enabledInManifest] is what the manifest says before anything is
 * switched (a test keeps it true to the manifest). Android has no automatic light and dark launcher icon: the app shows one entry or
 * the other (docs/ICON.md, "Light and dark").
 */
enum class Launcher(val alias: String, val enabledInManifest: Boolean) {
    DARK("com.markfoundry.gallery.LauncherDark", true),
    LIGHT("com.markfoundry.gallery.LauncherLight", false),
    ;

    val other: Launcher get() = if (this == DARK) LIGHT else DARK
}

/** Which launcher entry a choice shows, and when it may be switched. Pure. */
object AppIconPolicy {
    /**
     * Whether the app leaving the screen is a moment to switch the launcher entry. Disabling the entry that started the running
     * task makes Android remove the WHOLE task: MainActivity and every activity it opened without a task of its own (the document
     * picker, the share sheet, a settings page). So the switch waits for a stop that is the user leaving the app, not one that is
     * the app going into another activity of its task or the screen going off.
     * - [changingConfigurations]: the activity is being recreated, nothing left.
     * - [finishing]: the user backed out; the task ends anyway.
     * - [interactive]: the screen is on. [taskTopIsMainActivity]: nothing of this task is in front of MainActivity.
     */
    fun mayApplyOnStop(finishing: Boolean, changingConfigurations: Boolean, interactive: Boolean, taskTopIsMainActivity: Boolean): Boolean =
        !changingConfigurations && (finishing || (interactive && taskTopIsMainActivity))

    /**
     * [systemIsDark] is the PHONE's theme (the activity's uiMode night bit), not the app's own Theme setting: a phone in dark mode with the
     * app set to Light still gets the dark icon, as the home screen around it is dark.
     */
    fun target(choice: AppIconChoice, systemIsDark: Boolean): Launcher = when (choice) {
        AppIconChoice.DARK -> Launcher.DARK
        AppIconChoice.LIGHT -> Launcher.LIGHT
        AppIconChoice.SYSTEM -> if (systemIsDark) Launcher.DARK else Launcher.LIGHT
    }
}

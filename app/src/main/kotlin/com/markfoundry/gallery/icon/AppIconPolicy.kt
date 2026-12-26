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

/** Which launcher entry a choice shows. Pure. */
object AppIconPolicy {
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

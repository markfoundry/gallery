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

/**
 * What the policy asks about an activity stop (docs/ICON.md). Every fact is read when it is asked for, in the order of [AppIconPolicy.mayApplyOnStop],
 * so the ones that cost a system call (the screen, a call, the task's top activity) are read last, and not at all when an earlier one already said no.
 */
interface StopFacts {
    /** The activity is being recreated (rotation, a configuration change); nothing was left. */
    val changingConfigurations: Boolean

    /** The user backed out: the task ends anyway. */
    val finishing: Boolean

    /** Work that dies with the task is running ([IconSwitchHold]). */
    val held: Boolean

    /** The activity started another one (a picker, a share sheet, a system dialog) and has not been in front since. */
    val handedOff: Boolean

    /** The screen is on (a system call). */
    val interactive: Boolean

    /** A call is ringing or going on (a system call): its screen takes over the phone without the user leaving the app. */
    val inCall: Boolean

    /** Nothing of this app's task is in front of MainActivity (a system call). */
    val taskTopIsMainActivity: Boolean
}

/** Which launcher entry a choice shows, and when it may be switched. Pure. */
object AppIconPolicy {
    /**
     * Whether the app leaving the screen is a moment to switch the launcher entry. Disabling the entry that started the running
     * task makes Android remove the WHOLE task: MainActivity and every activity it opened without a task of its own (the document
     * picker, the share sheet, a settings page), and what lives in them. So the switch waits for a stop that is the user leaving the
     * app, not one that is the app going into another activity, the screen going off or work that would be lost. In this order, the
     * cheap facts first:
     * - [StopFacts.changingConfigurations]: recreated, nothing left: no.
     * - [StopFacts.held]: work that dies with the task is running: no, and the switch stays pending.
     * - [StopFacts.handedOff]: the app started another activity (a chooser, a picker, a dialog), possibly in another task, so MainActivity
     *   stops as the top of its own task although the user has not left: no.
     * - [StopFacts.finishing]: the user backed out; the task ends anyway: yes.
     * - not [StopFacts.interactive] (screen off), [StopFacts.inCall]: no.
     * - otherwise yes when nothing of the task is in front of MainActivity ([StopFacts.taskTopIsMainActivity]).
     */
    fun mayApplyOnStop(f: StopFacts): Boolean = when {
        f.changingConfigurations -> false
        f.held -> false
        f.handedOff -> false
        f.finishing -> true
        !f.interactive -> false
        f.inCall -> false
        else -> f.taskTopIsMainActivity
    }

    /**
     * Whether the activity on top of the task is MainActivity ([mainClassName]): by its own class name, or by the name of one of the
     * two launcher entries, which are MainActivity under another name. Null (the task could not be read) is "no".
     */
    fun isMainActivityOnTop(topClassName: String?, mainClassName: String): Boolean =
        topClassName != null && (topClassName == mainClassName || Launcher.entries.any { it.alias == topClassName })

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

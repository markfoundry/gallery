package com.markfoundry.gallery

/**
 * The app's name as the screens say it, and its lowercase form for file names. Both come from `appName` in gradle.properties,
 * the same line that sets the launcher label (`@string/app_name`), so renaming the app is that one line plus the launcher icon
 * (docs/play/BUILD-AND-RELEASE.md, "Renaming"). Constants, so the `const val` texts of the screens can use them in templates.
 * `AppInfoTest` fails on a screen text that spells the name out.
 */
object AppInfo {
    const val NAME: String = BuildConfig.APP_NAME

    /** `photos` for "Photos": the start of the names of files the app writes (Vault export, recovery file). */
    const val SLUG: String = BuildConfig.APP_SLUG

    /** False while the name is a working name (`appNameIsFinal` in gradle.properties): About then says so. */
    const val NAME_IS_FINAL: Boolean = BuildConfig.APP_NAME_IS_FINAL
}

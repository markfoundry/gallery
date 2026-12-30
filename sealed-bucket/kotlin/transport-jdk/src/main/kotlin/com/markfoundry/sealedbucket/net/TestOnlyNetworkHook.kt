package com.markfoundry.sealedbucket.net

/**
 * Marks a declaration in `net/` that exists for the unit tests and the debug harness only (a local server, plain http).
 * The app must never call one: `NetworkOnlyInNetTest` finds every marked declaration in the source, whatever it is
 * called, and fails when any main source outside its own file uses it, so renaming one cannot hide it from the check.
 */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CONSTRUCTOR)
annotation class TestOnlyNetworkHook

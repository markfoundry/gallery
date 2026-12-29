// Applied by every module whose unit tests reach the Rust library (cloudcore-rust, cloudcore, cloudcore-jdk, app): JNA's classes and the
// macOS build of libgcb_ffi are on the test JVM's path, and built first. The tasks live in :cloudcore-rust and are named by path in
// dependsOn only, because a project configured before it cannot see its tasks. NEVER by `files(...).builtBy(":path")`: Gradle resolves
// that path while it fingerprints another task's inputs, on a worker thread, and the build hangs for good. This is the one place that
// changes when JNA comes from Maven Central (decision D1).
val rustModule = rootProject.layout.projectDirectory.dir("cloudcore-rust")
val studioHome = providers.gradleProperty("androidStudioHome").orElse("/Applications/Android Studio.app/Contents")

dependencies {
    add("testRuntimeOnly", files(rustModule.dir("build/jna-studio")))
}

tasks.withType<Test>().configureEach {
    dependsOn(":cloudcore-rust:hostLib", ":cloudcore-rust:jnaFromStudio")
    // Studio's JNA classes on the test classpath. The app's tests need this in doFirst: the Android plugin drops the folder given to
    // testRuntimeOnly above, and a classpath += made while configuring is overwritten by it too.
    val jnaClasses = files(rustModule.dir("build/jna-studio"))
    doFirst { classpath += jnaClasses }
    // The library the JVM loads: a changed one runs the tests again.
    inputs.file(rustModule.file("build/host/libgcb_ffi.dylib")).withPropertyName("rustHostLib")
    // INTERIM (D1): Studio's JNA native library, because the cached JNA jar has none for an arm64 Mac, and never a JNA found on the system.
    jvmArgs("-Djna.nosys=true", "-Djna.boot.library.path=${studioHome.get()}/lib/jna/aarch64", "-Djna.library.path=${rustModule.dir("build/host").asFile.absolutePath}")
}

// Applied by every module whose unit tests reach the Rust library (rust-bridge, core, transport-jdk, oracle, and a host app such as the
// gallery's :app, which applies this file by its path): JNA's jar (it carries the macOS arm64 library) and the host build of libgcb_ffi are on
// the test JVM's path, and built first. The task lives in :rust-bridge of the package's build and is named in dependsOn only, because a
// project configured before it cannot see its tasks. NEVER by `files(...).builtBy(":path")`: Gradle resolves that path while it fingerprints
// another task's inputs, on a worker thread, and the build hangs for good.
//
// The module is found from this file's own place (kotlin/gradle/), so the same lines serve the package's build and a build that includes it.
val packageBuild: File = buildscript.sourceFile!!.parentFile.parentFile.canonicalFile
val rustModule: File = File(packageBuild, "rust-bridge")
val hostLib: Any = if (rootDir.canonicalFile == packageBuild) {
    ":rust-bridge:hostLib"
} else {
    gradle.includedBuilds.single { it.projectDir.canonicalFile == packageBuild }.task(":rust-bridge:hostLib")
}

dependencies {
    add("testRuntimeOnly", "net.java.dev.jna:jna:${providers.gradleProperty("jnaVersion").get()}")
}

tasks.withType<Test>().configureEach {
    dependsOn(hostLib)
    // The library the JVM loads: a changed one runs the tests again.
    inputs.file(File(rustModule, "build/host/libgcb_ffi.dylib")).withPropertyName("rustHostLib")
    jvmArgs("-Djna.library.path=${File(rustModule, "build/host").absolutePath}")
}

// Applied by every module whose unit tests reach the Rust library (cloudcore-rust, cloudcore, cloudcore-jdk, app): JNA's jar (it carries the
// macOS arm64 library) and the host build of libgcb_ffi are on the test JVM's path, and built first. The task lives in :cloudcore-rust and is
// named by path in dependsOn only, because a project configured before it cannot see its tasks. NEVER by `files(...).builtBy(":path")`:
// Gradle resolves that path while it fingerprints another task's inputs, on a worker thread, and the build hangs for good.
val rustModule = rootProject.layout.projectDirectory.dir("cloudcore-rust")

dependencies {
    add("testRuntimeOnly", "net.java.dev.jna:jna:${providers.gradleProperty("jnaVersion").get()}")
}

tasks.withType<Test>().configureEach {
    dependsOn(":cloudcore-rust:hostLib")
    // The library the JVM loads: a changed one runs the tests again.
    inputs.file(rustModule.file("build/host/libgcb_ffi.dylib")).withPropertyName("rustHostLib")
    jvmArgs("-Djna.library.path=${rustModule.dir("build/host").asFile.absolutePath}")
}
